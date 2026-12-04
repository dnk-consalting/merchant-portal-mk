package az.millikart.auth.service;

import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditLogService;
import jakarta.annotation.PreDestroy;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

// Письма шлём в своём потоке после коммита: иначе по времени ответа видно, есть ли такой логин. Ссылка из
// неотправленного письма гасится.
@Component
public class PasswordResetMailer {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailer.class);

    // Для мониторинга: почтовый сервер не принял письмо.
    static final String MAIL_SEND_FAILED_MARKER = "MAIL_SEND_FAILED";

    // При переполнении письмо считается неотправленным, запрос не ждёт.
    private static final int QUEUE_CAPACITY = 100;

    // Ответ SMTP бывает многострочным: в лог и журнал кладём одну строку не длиннее этого.
    private static final int REASON_MAX = 300;

    // Логотип вложен в письмо: картинки data: Gmail не показывает, а внешний адрес зависит от портала. Текстовая
    // версия нужна спам-фильтрам и клиентам без HTML.
    static final String LOGO_CID = "millikart-logo";
    private static final ClassPathResource LOGO = new ClassPathResource("mail/millikart-logo.png");
    private static final String LINK_HTML = template("mail/password-reset-link.html");
    private static final String NOTICE_HTML = template("mail/password-changed.html");

    private final ObjectProvider<JavaMailSender> mailSender;
    private final PasswordResetService passwordReset;
    private final AuditLogService auditLogService;
    private final String from;
    private final Duration failureSignalInterval;
    private final ThreadPoolExecutor executor;
    private final AtomicReference<Instant> lastFailureSignal = new AtomicReference<>();

    public PasswordResetMailer(ObjectProvider<JavaMailSender> mailSender,
                               PasswordResetService passwordReset,
                               AuditLogService auditLogService,
                               @Value("${auth.password-reset.mail-from:}") String from,
                               @Value("${auth.password-reset.failure-signal-interval}") Duration failureSignalInterval) {
        if (failureSignalInterval == null || failureSignalInterval.isNegative() || failureSignalInterval.isZero()) {
            throw new IllegalStateException("auth.password-reset.failure-signal-interval must be a positive duration, got "
                    + failureSignalInterval);
        }
        this.mailSender = mailSender;
        this.passwordReset = passwordReset;
        this.auditLogService = auditLogService;
        this.from = from;
        this.failureSignalInterval = failureSignalInterval;
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "password-reset-mail");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    public void sendResetLink(UUID tokenId, String to, String url) {
        long minutes = passwordReset.getLinkTtl().toMinutes();
        String text = """
                Salam!

                MilliKart Merchant Portal-da parolunuzun bərpası üçün sorğu alındı. Yeni parol təyin etmək üçün \
                linki açın:
                %1$s

                Link %2$d dəqiqə ərzində və yalnız bir dəfə işləyir. Parolu dəyişmək üçün autentifikator \
                tətbiqindən kod və ya ehtiyat kod da lazım olacaq.
                Sorğunu siz göndərməmisinizsə, bu məktuba məhəl qoymayın — parolunuz dəyişməyəcək.

                ---

                Hello,

                We received a request to reset your MilliKart Merchant Portal password. Open the link to set a new \
                password:
                %1$s

                The link works once and for %2$d minutes. You will also need a code from your authenticator app or a \
                backup code.
                If you did not request this, ignore this email — your password will not change.
                """.formatted(url, minutes);
        submit(to, "Parolun bərpası · Password reset", text, linkHtml(url, minutes), "link", tokenId);
    }

    // Чтобы владелец сразу узнал, если пароль сменил не он.
    public void sendPasswordChanged(String to) {
        String text = """
                Salam!

                MilliKart Merchant Portal-da parolunuz e-poçtla göndərilmiş link vasitəsilə dəyişdirildi.
                Bunu siz etməmisinizsə, dərhal administratorunuzla əlaqə saxlayın.

                ---

                Hello,

                Your MilliKart Merchant Portal password was changed with a link sent by email.
                If this was not you, contact your administrator at once.
                """;
        submit(to, "Parolunuz dəyişdirildi · Your password was changed", text, NOTICE_HTML, "notice", null);
    }

    // Адрес экранировать: кавычка в PORTAL_BASE_URL сломает разметку.
    static String linkHtml(String url, long minutes) {
        return LINK_HTML.replace("{{link}}", HtmlUtils.htmlEscape(url)).replace("{{minutes}}", Long.toString(minutes));
    }

    private void submit(String to, String subject, String text, String html, String what,
                        UUID tokenIdToVoidOnFailure) {
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        try {
            executor.execute(() -> {
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                try {
                    send(to, subject, text, html, what, tokenIdToVoidOnFailure);
                } finally {
                    MDC.clear();
                }
            });
        } catch (RejectedExecutionException e) {
            failed(to, what, tokenIdToVoidOnFailure, "the outgoing mail queue is full");
        }
    }

    private void send(String to, String subject, String text, String html, String what,
                      UUID tokenIdToVoidOnFailure) {
        JavaMailSender sender = mailSender.getIfAvailable();
        if (sender == null) {
            failed(to, what, tokenIdToVoidOnFailure, "no mail sender is configured");
            return;
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                    StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, html);
            helper.addInline(LOGO_CID, LOGO);
            sender.send(message);
            log.info("Password reset {} sent to {}", what, to);
        } catch (MessagingException | RuntimeException e) {
            failed(to, what, tokenIdToVoidOnFailure, reasonOf(e));
        }
    }

    private void failed(String to, String what, UUID tokenIdToVoidOnFailure, String reason) {
        if (tokenIdToVoidOnFailure != null) {
            try {
                passwordReset.consume(tokenIdToVoidOnFailure, Instant.now());
            } catch (RuntimeException e) {
                log.warn("Could not void the reset link of an unsent email to {}: {}", to, e.getMessage());
            }
        }
        if (claimFailureSignal(Instant.now())) {
            log.error("{}: password reset {} to {} not sent: {}", MAIL_SEND_FAILED_MARKER, what, to, reason);
            try {
                auditLogService.logUnresolved(AuditEntity.AUTH, to, AuditAction.PASSWORD_RESET_REQUEST, null, null,
                        "Mail server did not accept the password reset " + what + "; further failures within "
                                + failureSignalInterval + " are logged as warnings only. Reason: " + reason);
            } catch (RuntimeException e) {
                log.warn("Could not record the mail failure in the audit log: {}", e.getMessage());
            }
        } else {
            log.warn("Password reset {} to {} not sent: {}", what, to, reason);
        }
    }

    // Берём самую глубокую причину: в ней ответ почтового сервера. Пароля и текста письма там нет.
    static String reasonOf(Throwable failure) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
        String message = cause.getMessage() == null ? "" : cause.getMessage().replaceAll("\\s+", " ").trim();
        String reason = cause.getClass().getSimpleName() + (message.isEmpty() ? "" : ": " + message);
        return reason.length() > REASON_MAX ? reason.substring(0, REASON_MAX) + "…" : reason;
    }

    // Читается при загрузке класса: без шаблона сервис не запустится, а не потеряет письма.
    private static String template(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Mail template " + path + " is missing", e);
        }
    }

    // Один сигнал за окно: сбой почты на сотне запросов — одна тревога.
    private boolean claimFailureSignal(Instant now) {
        Instant last = lastFailureSignal.get();
        if (last != null && now.isBefore(last.plus(failureSignalInterval))) {
            return false;
        }
        return lastFailureSignal.compareAndSet(last, now);
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
            log.warn("Password reset mail queue did not drain on shutdown; {} email(s) dropped",
                    executor.shutdownNow().size());
        }
    }
}
