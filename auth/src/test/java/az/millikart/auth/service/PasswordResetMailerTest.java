package az.millikart.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.mail.AuthenticationFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

// Р-144: MAIL_SEND_FAILED обязан нести ответ почтового сервера, а не текст обёртки Spring. Без него неверный пароль
// приложения Gmail («535-5.7.8») выглядел в логе как «Authentication failed», и причину искали подключением вручную.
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
}
