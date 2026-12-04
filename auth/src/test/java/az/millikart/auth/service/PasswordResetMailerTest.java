package az.millikart.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.mail.AuthenticationFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

// В логе должен быть ответ почтового сервера: по тексту обёртки Spring причину не найти.
class PasswordResetMailerTest {

    @Test
    void theReason_isTheServerReply_onOneLine() {
        MailAuthenticationException failure = new MailAuthenticationException(new AuthenticationFailedException(
                "535-5.7.8 Username and Password not accepted. For more information, go to\n"
                        + "535 5.7.8  https://support.google.com/mail/?p=BadCredentials"));

        assertEquals("AuthenticationFailedException: 535-5.7.8 Username and Password not accepted. For more "
                        + "information, go to 535 5.7.8 https://support.google.com/mail/?p=BadCredentials",
                PasswordResetMailer.reasonOf(failure));
    }

    @Test
    void aFailureWithoutCause_isReportedAsItself_andALongReplyIsCut() {
        assertEquals("MailSendException: connection refused",
                PasswordResetMailer.reasonOf(new MailSendException("connection refused")));

        String reason = PasswordResetMailer.reasonOf(new MailSendException("x".repeat(1_000)));
        assertTrue(reason.length() <= 301, "one bounded line in the log and in the audit details");
    }

    // Адрес ссылки экранируется, иначе кавычка или «<» сломает письмо.
    @Test
    void theLinkInTheHtml_isEscaped_andEveryPlaceholderIsFilled() {
        String html = PasswordResetMailer.linkHtml("https://portal.test/?a=1&b=\"<x>\"#token=abc", 30);

        assertTrue(html.contains("href=\"https://portal.test/?a=1&amp;b=&quot;&lt;x&gt;&quot;#token=abc\""));
        assertFalse(html.contains("<x>"));
        assertTrue(html.contains("30 dəqiqə"));
        assertFalse(html.contains("{{"), "every placeholder is filled");
    }
}
