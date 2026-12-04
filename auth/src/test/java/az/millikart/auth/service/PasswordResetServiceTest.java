package az.millikart.auth.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import az.millikart.auth.repository.PasswordResetTokenRepository;
import java.time.Duration;
import org.junit.jupiter.api.Test;

// Включённый сброс без почты не даёт сервису стартовать, а без второго фактора сброс не работает.
class PasswordResetServiceTest {

    private static PasswordResetService service(boolean enabled, boolean mfa, String host, String from, String baseUrl) {
        return new PasswordResetService(enabled, mfa, Duration.ofMinutes(30), Duration.ofMinutes(5), 10,
                Duration.ofMinutes(15), baseUrl, from, host, mock(PasswordResetTokenRepository.class));
    }

    @Test
    void enabledWithoutMailHostSenderOrPortalAddress_refusesToStart() {
        assertThrows(IllegalStateException.class, () -> service(true, true, "", "portal@example.test", "https://p"));
        assertThrows(IllegalStateException.class, () -> service(true, true, "smtp.example.test", "", "https://p"));
        assertThrows(IllegalStateException.class, () -> service(true, true, "smtp.example.test", "portal@example.test", ""));
        assertThrows(IllegalStateException.class,
                () -> service(true, true, "smtp.example.test", "portal@example.test", "portal.example.test"));
    }

    @Test
    void offByDefault_needsNoMail_andIsOffWithoutTheSecondFactor() {
        assertFalse(service(false, true, "", "", "").isActive());
        assertFalse(service(true, false, "smtp.example.test", "portal@example.test", "https://p").isActive());
        assertTrue(service(true, true, "smtp.example.test", "portal@example.test", "https://p").isActive());
    }
}
