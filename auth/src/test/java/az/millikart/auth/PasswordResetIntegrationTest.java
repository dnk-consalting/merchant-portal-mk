package az.millikart.auth;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.auth.domain.Company;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.LoginRequest;
import az.millikart.auth.dto.PasswordResetConfirmRequest;
import az.millikart.auth.dto.PasswordResetRequest;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.auth.security.Totp;
import az.millikart.auth.service.MfaService;
import az.millikart.auth.service.RefreshTokenService;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// Восстановление пароля по почте и коду второго фактора (Р-144). Цена ошибки — захват учётки по одному ящику, ссылка,
// которая работает дважды, или ответ, по которому перебором находят логины портала. Свой контекст: в остальных тестах
// сброс и второй фактор выключены. Почта — GreenMail на динамическом порту; повтор письма — через 2 с, а не 5 минут.
@SpringBootTest(properties = {
        "auth.mfa.enabled=true",
        "auth.password-reset.enabled=true",
        "auth.password-reset.resend-after=PT2S",
        "auth.password-reset.portal-base-url=https://portal.example.test/",
        "auth.password-reset.mail-from=portal@example.test",
        "spring.mail.properties.mail.smtp.auth=false",
        "spring.mail.properties.mail.smtp.starttls.enable=false",
        "spring.mail.properties.mail.smtp.starttls.required=false"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PasswordResetIntegrationTest {

    @RegisterExtension
    static final GreenMailExtension SMTP = new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
            .withPerMethodLifecycle(false);

    @DynamicPropertySource
    static void mailServer(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
    }

    // Счётчики частоты живут в памяти контекста весь прогон: у каждого теста свои логины и свой адрес.
    private static final AtomicInteger NEXT = new AtomicInteger(200);
    private static final String PASSWORD = "Password123!";
    private static final String NEW_PASSWORD = "BrandNewPassword456!";
    private static final String INVALID_LINK = "The password reset link is invalid or expired. Request a new one.";
    private static final Pattern LINK = Pattern.compile("https://portal\\.example\\.test/reset-password#token=([A-Za-z0-9_-]+)");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MfaService mfaService;

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AuditLogTestRepository auditLogs;

    @SpyBean
    private JavaMailSender mailSender;

    private String clientAddress;

    private record Account(String login, String secret, UUID id) {
    }

    @BeforeEach
    void setUp() throws Exception {
        clientAddress = "198.51.100." + NEXT.getAndIncrement();
        SMTP.purgeEmailFromAllMailboxes();
        jdbcTemplate.update("DELETE FROM password_reset_tokens");
        jdbcTemplate.update("DELETE FROM mfa_challenges");
        jdbcTemplate.update("DELETE FROM mfa_backup_codes");
        userRepository.deleteAll();
        companyRepository.deleteAll();
        auditLogs.deleteAll();
        companyRepository.save(Company.builder().id("comp-01").name("MilliKart LLC").status("ACTIVE").build());
    }

    // Главный путь: письмо со ссылкой, новый пароль и код из приложения. Пароль сменён, сессии закрыты, ссылка
    // израсходована, владельцу ушло уведомление; ни токен ссылки, ни пароль не попали в лог.
    @Test
    void theEmailedLinkAndTheCode_changeThePassword_endEverySession_andNotifyTheOwner(CapturedOutput output)
            throws Exception {
        Account account = enrolled("COMPANY_MANAGER");
        RefreshTokenService.IssuedRefreshToken session = refreshTokenService.issue(account.id(), UUID.randomUUID(),
                Instant.now(), Instant.now());

        request(account.login()).andExpect(status().isAccepted()).andExpect(content().string(""));
        MimeMessage email = awaitEmails(1).get(0);
        assertEquals(account.login(), email.getAllRecipients()[0].toString());
        assertEquals("portal@example.test", email.getFrom()[0].toString());
        String token = linkTokenOf(email);

        confirm(token, NEW_PASSWORD, codeOf(account.secret())).andExpect(status().isNoContent());

        assertTrue(passwordEncoder.matches(NEW_PASSWORD, user(account.login()).getPasswordHash()));
        login(account.login(), NEW_PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.mfaRequired", is(true)));
        login(account.login(), PASSWORD).andExpect(status().isBadRequest());
        assertTrue(refreshTokenService.find(session.token()).orElseThrow().isRevoked(), "every session must end");
        assertEquals(0, liveLinks(account.id()));
        confirm(token, "AnotherPassword789!", nextCodeOf(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_LINK)))
                .andExpect(jsonPath("$.code", is("INVALID_RESET_LINK")));

        List<MimeMessage> emails = awaitEmails(2);
        assertTrue(emails.get(1).getSubject().contains("Your password was changed"));
        assertFalse(textOf(emails.get(1)).contains("#token="), "the notice carries no link");
        assertFalse(htmlOf(emails.get(1)).contains("#token="), "the notice carries no link");

        assertEquals(1, records("AUTH", "PASSWORD_RESET_REQUEST", AuditOutcome.SUCCESS).size());
        assertEquals(1, records("USER", "PASSWORD_RESET", AuditOutcome.SUCCESS).size());
        assertFalse(output.getAll().contains(token), "the link token must never reach the log");
        assertFalse(output.getAll().contains(NEW_PASSWORD), "the password must never reach the log");
    }

    // Письмо — HTML с той же ссылкой, что в простом тексте, и логотипом внутри письма: data:-картинку Gmail не
    // показывает, внешняя зависит от портала, а письмо без текстовой части хуже проходит спам-фильтры.
    @Test
    void theEmail_isHtmlBesideThePlainText_withTheSameLink_andTheLogoInside() throws Exception {
        Account account = enrolled("COMPANY_MANAGER");

        request(account.login()).andExpect(status().isAccepted());
        MimeMessage email = awaitEmails(1).get(0);
        String token = linkTokenOf(email);
        String html = htmlOf(email);

        assertTrue(html.contains("href=\"https://portal.example.test/reset-password#token=" + token + "\""),
                "the button opens the same link as the plain text");
        assertTrue(html.contains("src=\"cid:millikart-logo\""));
        assertFalse(html.contains("{{"), "every placeholder is filled");
        assertTrue(hasInlineImage(email, "<millikart-logo>"), "the logo travels inside the email");
    }

    // Один и тот же 202 без тела на любой логин: нет такого, без второго фактора, заблокирован, администратор.
    // Письма и ссылки нет, причина — только в журнале, который запрашивающему не виден.
    @Test
    void everyIneligibleLogin_getsTheSameAnswer_andNoLink() throws Exception {
        Account noFactor = plain("COMPANY_MANAGER", "ACTIVE");
        Account blocked = enrolledWithStatus("COMPANY_HEAD", "BLOCKED");
        Account admin = enrolled("SYSTEM_ADMIN");
        String nobody = nextLogin();

        for (String login : List.of(nobody, noFactor.login(), blocked.login(), admin.login())) {
            request(login).andExpect(status().isAccepted()).andExpect(content().string(""));
        }

        assertEquals(0, countLinks());
        assertFalse(SMTP.waitForIncomingEmail(500, 1), "no email for an ineligible login");
        List<AuditLog> denied = records("AUTH", "PASSWORD_RESET_REQUEST", AuditOutcome.DENIED);
        assertEquals(4, denied.size());
        assertTrue(detailsOf(denied, admin.login()).contains("only by another administrator"));
        assertTrue(detailsOf(denied, noFactor.login()).contains("second factor not set up"));
        assertTrue(detailsOf(denied, blocked.login()).contains("account status BLOCKED"));
        assertTrue(detailsOf(denied, nobody).contains("no such account"));
    }

    // Одно письмо на логин за resend-after; следующее гасит прежнюю ссылку — живой остаётся только последняя.
    @Test
    void aSecondEmail_waitsTheResendInterval_andVoidsThePreviousLink() throws Exception {
        Account account = enrolled("COMPANY_MANAGER");

        request(account.login()).andExpect(status().isAccepted());
        String first = linkTokenOf(awaitEmails(1).get(0));
        request(account.login()).andExpect(status().isAccepted());
        assertFalse(SMTP.waitForIncomingEmail(500, 2), "a second email within the resend interval");
        assertEquals(1, countLinks());

        Thread.sleep(2_100);
        request(account.login()).andExpect(status().isAccepted());
        String second = linkTokenOf(awaitEmails(2).get(1));

        confirm(first, NEW_PASSWORD, codeOf(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_LINK)))
                .andExpect(jsonPath("$.code", is("INVALID_RESET_LINK")));
        confirm(second, NEW_PASSWORD, codeOf(account.secret())).andExpect(status().isNoContent());
    }

    // Неверный код — неудача входа: ссылка остаётся, шесть неудач запирают учётку, как на входе (Р-28, Р-141).
    @Test
    void wrongCodes_countAsFailedSignIns_andLockTheAccount() throws Exception {
        Account account = enrolled("COMPANY_MANAGER");
        String token = requestLink(account);

        confirm(token, NEW_PASSWORD, wrongCodeFor(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Invalid code")))
                .andExpect(jsonPath("$.code", is("INVALID_CODE")));
        assertEquals(1, user(account.login()).getFailedLoginAttempts());
        assertEquals(1, liveLinks(account.id()), "a wrong code leaves the link alive");
        for (int i = 0; i < 5; i++) {
            confirm(token, NEW_PASSWORD, wrongCodeFor(account.secret())).andExpect(status().isBadRequest());
        }

        assertNotNull(user(account.login()).getLockoutUntil());
        confirm(token, NEW_PASSWORD, codeOf(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Account is locked")))
                .andExpect(jsonPath("$.code", is("ACCOUNT_LOCKED")))
                .andExpect(header().exists("Retry-After"));
        assertTrue(passwordEncoder.matches(PASSWORD, user(account.login()).getPasswordHash()));
        assertEquals(1, records("AUTH", "LOCKOUT", AuditOutcome.DENIED).size());
    }

    // Резервный код вместо приложения — для того, кто потерял телефон, но сохранил коды (Р-142); код гаснет.
    @Test
    void aBackupCode_isAccepted_andUsedUp() throws Exception {
        Account account = enrolled("COMPANY_EMPLOYEE");
        List<String> codes = mfaService.issueBackupCodes(account.id(), Instant.now());
        String token = requestLink(account);

        confirm(token, NEW_PASSWORD, codes.get(0)).andExpect(status().isNoContent());

        assertEquals(9, mfaService.backupCodesLeft(account.id()));
        assertTrue(records("USER", "PASSWORD_RESET", AuditOutcome.SUCCESS).get(0).getDetails().contains("backup code"));
    }

    // Недавний пароль отвергается после кода и не тратит ссылку: держатель ссылки без телефона не узнаёт, был ли
    // пароль среди прежних, а владелец повторяет со следующим кодом.
    @Test
    void aRecentPassword_isRefusedAfterTheCode_andKeepsTheLink() throws Exception {
        Account account = enrolled("COMPANY_MANAGER");
        String token = requestLink(account);

        confirm(token, PASSWORD, wrongCodeFor(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Invalid code")))
                .andExpect(jsonPath("$.code", is("INVALID_CODE")));
        confirm(token, PASSWORD, codeOf(account.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("must differ")))
                .andExpect(jsonPath("$.code", is("PASSWORD_RECENTLY_USED")));

        assertEquals(1, liveLinks(account.id()));
        confirm(token, NEW_PASSWORD, nextCodeOf(account.secret())).andExpect(status().isNoContent());
    }

    // Мусор, истёкшая ссылка и учётка, ставшая администратором после письма, — один и тот же отказ.
    @Test
    void aForeignExpiredOrNoLongerEligibleLink_isRefusedTheSameWay() throws Exception {
        Account expired = enrolled("COMPANY_MANAGER");
        String expiredToken = requestLink(expired);
        jdbcTemplate.update("UPDATE password_reset_tokens SET expires_at = created_at WHERE user_id = ?", expired.id());
        Account promoted = enrolled("COMPANY_HEAD");
        String promotedToken = requestLink(promoted);
        jdbcTemplate.update("UPDATE users SET role = 'SYSTEM_ADMIN' WHERE id = ?", promoted.id());

        confirm("not-a-link-token", NEW_PASSWORD, codeOf(expired.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_LINK)))
                .andExpect(jsonPath("$.code", is("INVALID_RESET_LINK")));
        confirm(expiredToken, NEW_PASSWORD, codeOf(expired.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_LINK)))
                .andExpect(jsonPath("$.code", is("INVALID_RESET_LINK")));
        confirm(promotedToken, NEW_PASSWORD, codeOf(promoted.secret())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_LINK)))
                .andExpect(jsonPath("$.code", is("INVALID_RESET_LINK")));

        assertTrue(passwordEncoder.matches(PASSWORD, user(promoted.login()).getPasswordHash()));
        assertTrue(detailsOf(records("AUTH", "PASSWORD_RESET", AuditOutcome.DENIED), promoted.login())
                .contains("only by another administrator"));
    }

    // Почтовый сервер не принял письмо: ответ тот же, ссылка из неотправленного письма погашена, а сигнал —
    // одна запись UNRESOLVED на окно, сколько бы писем ни упало.
    @Test
    void anUnreachableMailServer_voidsTheLink_andSignalsOncePerWindow() throws Exception {
        doThrow(new MailSendException("connection refused")).when(mailSender).send(any(MimeMessage.class));
        List<Account> accounts = List.of(enrolled("COMPANY_MANAGER"), enrolled("COMPANY_HEAD"), enrolled("COMPANY_EMPLOYEE"));

        for (Account account : accounts) {
            request(account.login()).andExpect(status().isAccepted()).andExpect(content().string(""));
        }

        await(() -> accounts.stream().allMatch(account -> countLinks(account.id()) == 1 && liveLinks(account.id()) == 0));
        await(() -> !records("AUTH", "PASSWORD_RESET_REQUEST", AuditOutcome.UNRESOLVED).isEmpty());
        Thread.sleep(300);
        assertEquals(1, records("AUTH", "PASSWORD_RESET_REQUEST", AuditOutcome.UNRESOLVED).size());
    }

    // Лимит запросов с адреса: сверх него запрос молча не обрабатывается — ответ тот же, журнал один раз за окно.
    @Test
    void requestsOverTheAddressLimit_areIgnoredSilently_andLoggedOnce() throws Exception {
        for (int i = 0; i < 10; i++) {
            request(nextLogin()).andExpect(status().isAccepted());
        }
        Account account = enrolled("COMPANY_MANAGER");

        request(account.login()).andExpect(status().isAccepted()).andExpect(content().string(""));
        request(nextLogin()).andExpect(status().isAccepted());

        assertEquals(0, countLinks());
        assertEquals(1, records("AUTH", "RATE_LIMIT", AuditOutcome.DENIED).size());
    }

    // Форма входа берёт признак и сроки отсюда: ссылки «Забыли пароль?» без включённого сброса нет (Р-48).
    @Test
    void theConfig_tellsTheFormThatTheResetIsOn_andItsLinkLifetime() throws Exception {
        mockMvc.perform(get("/api/v1/auth/password-reset/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled", is(true)))
                .andExpect(jsonPath("$.linkTtlMinutes", is(30)));
    }

    // Хелперы

    private String requestLink(Account account) throws Exception {
        int before = SMTP.getReceivedMessages().length;
        request(account.login()).andExpect(status().isAccepted());
        return linkTokenOf(awaitEmails(before + 1).get(before));
    }

    private Account enrolled(String role) {
        return enrolledWithStatus(role, "ACTIVE");
    }

    private Account enrolledWithStatus(String role, String status) {
        Account plain = plain(role, status);
        User user = user(plain.login());
        String secret = mfaService.startEnrollment(user).secret();
        user.setMfaEnabledAt(Instant.now());
        userRepository.save(user);
        return new Account(plain.login(), secret, plain.id());
    }

    private Account plain(String role, String status) {
        String login = nextLogin();
        User saved = userRepository.save(User.builder()
                .username(login)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .fullName(login)
                .role(role)
                .companyId("SYSTEM_ADMIN".equals(role) ? null : "comp-01")
                .status(status)
                .build());
        return new Account(login, null, saved.getId());
    }

    private static String nextLogin() {
        return "reset-" + NEXT.getAndIncrement() + "@comp01.com";
    }

    private User user(String login) {
        return userRepository.findByUsername(login).orElseThrow();
    }

    private int countLinks() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM password_reset_tokens", Integer.class);
    }

    private int countLinks(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM password_reset_tokens WHERE user_id = ?",
                Integer.class, userId);
    }

    private int liveLinks(UUID userId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM password_reset_tokens WHERE user_id = ? AND used_at IS NULL", Integer.class, userId);
    }

    private List<AuditLog> records(String entityType, String action, AuditOutcome outcome) {
        return auditLogs.findAll().stream()
                .filter(r -> entityType.equals(r.getEntityType()) && action.equals(r.getAction())
                        && r.getOutcome() == outcome)
                .toList();
    }

    private static String detailsOf(List<AuditLog> records, String login) {
        return records.stream().filter(r -> login.equals(r.getEntityId())).findFirst().orElseThrow().getDetails();
    }

    private List<MimeMessage> awaitEmails(int count) {
        assertTrue(SMTP.waitForIncomingEmail(5_000, count), "expected " + count + " email(s)");
        return List.of(SMTP.getReceivedMessages());
    }

    private static String textOf(MimeMessage message) throws Exception {
        String text = partOf(message, "text/plain");
        assertNotNull(text, "the email must carry a plain text part");
        return text;
    }

    private static String htmlOf(MimeMessage message) throws Exception {
        String html = partOf(message, "text/html");
        assertNotNull(html, "the email must carry an HTML part");
        return html;
    }

    private static String partOf(Part part, String mimeType) throws Exception {
        if (part.isMimeType(mimeType)) {
            return String.valueOf(part.getContent());
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                String found = partOf(multipart.getBodyPart(i), mimeType);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean hasInlineImage(Part part, String contentId) throws Exception {
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                if (hasInlineImage(multipart.getBodyPart(i), contentId)) {
                    return true;
                }
            }
            return false;
        }
        String[] ids = part.getHeader("Content-ID");
        return part.isMimeType("image/png") && Part.INLINE.equalsIgnoreCase(part.getDisposition())
                && ids != null && contentId.equals(ids[0]);
    }

    private static String linkTokenOf(MimeMessage message) throws Exception {
        Matcher matcher = LINK.matcher(textOf(message));
        assertTrue(matcher.find(), "the email must carry the portal link");
        return matcher.group(1);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 5 s");
            }
            Thread.sleep(50);
        }
    }

    private static String codeOf(String secret) {
        return Totp.code(Totp.fromBase32(secret), Totp.stepAt(Instant.now()));
    }

    private static String nextCodeOf(String secret) {
        return Totp.code(Totp.fromBase32(secret), Totp.stepAt(Instant.now()) + 1);
    }

    // Не совпадает ни с одним кодом окна сервера — и при переходе на следующий шаг посреди теста.
    private static String wrongCodeFor(String secret) {
        long now = Totp.stepAt(Instant.now());
        Set<String> window = Set.of(Totp.code(Totp.fromBase32(secret), now - 1), Totp.code(Totp.fromBase32(secret), now),
                Totp.code(Totp.fromBase32(secret), now + 1), Totp.code(Totp.fromBase32(secret), now + 2));
        for (int candidate = 0; ; candidate++) {
            String code = String.format("%06d", candidate);
            if (!window.contains(code)) {
                return code;
            }
        }
    }

    private ResultActions request(String login) throws Exception {
        return mockMvc.perform(fromClient(post("/api/v1/auth/password-reset/request"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new PasswordResetRequest(login))));
    }

    private ResultActions confirm(String token, String newPassword, String code) throws Exception {
        return mockMvc.perform(fromClient(post("/api/v1/auth/password-reset/confirm"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new PasswordResetConfirmRequest(token, newPassword, code))));
    }

    private ResultActions login(String login, String password) throws Exception {
        return mockMvc.perform(fromClient(post("/api/v1/auth/login"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new LoginRequest(login, password))));
    }

    private MockHttpServletRequestBuilder fromClient(MockHttpServletRequestBuilder request) {
        return request.with(servletRequest -> {
            servletRequest.setRemoteAddr(clientAddress);
            return servletRequest;
        });
    }
}
