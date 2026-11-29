package az.millikart.auth.controller;

import az.millikart.auth.dto.ChangePasswordRequest;
import az.millikart.auth.dto.LoginRequest;
import az.millikart.auth.dto.LoginResponse;
import az.millikart.auth.dto.LogoutRequest;
import az.millikart.auth.dto.MfaSetupRequest;
import az.millikart.auth.dto.MfaSetupResponse;
import az.millikart.auth.dto.MfaVerifyRequest;
import az.millikart.auth.dto.PasswordResetConfigResponse;
import az.millikart.auth.dto.PasswordResetConfirmRequest;
import az.millikart.auth.dto.PasswordResetRequest;
import az.millikart.auth.dto.RefreshRequest;
import az.millikart.auth.service.AuthService;
import az.millikart.auth.service.PasswordResetService;
import az.millikart.common.web.ClientIp;
import az.millikart.common.web.TrustedProxies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Весь /api/v1/auth публичен (PublicEndpoints.PUBLIC_API): до входа предъявлять нечего, а refresh
// и logout зовут, когда access-токен потерян или истёк.
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final TrustedProxies trustedProxies;
    private final PasswordResetService passwordReset;

    public AuthController(AuthService authService, TrustedProxies trustedProxies, PasswordResetService passwordReset) {
        this.authService = authService;
        this.trustedProxies = trustedProxies;
        this.passwordReset = passwordReset;
    }

    // Адрес — только через ClientIp: по нему считается лимит попыток, и ручной разбор X-Forwarded-For
    // отдал бы ключ лимитера вызывающему.
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        return authService.login(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Обязательная смена пароля, пока сессии нет (Р-100); лимит и локаут — как у входа.
    @PostMapping("/change-password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest request, HttpServletRequest httpRequest) {
        return authService.changePassword(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Второй фактор (Р-141): шаг входа выдают /login и /change-password после верного пароля.
    @PostMapping("/mfa/setup")
    public MfaSetupResponse setupMfa(@Valid @RequestBody MfaSetupRequest request) {
        return authService.setupMfa(request);
    }

    // Лимит и локаут — как у входа: неверный код считается неудачей.
    @PostMapping("/mfa/verify")
    public LoginResponse verifyMfa(@Valid @RequestBody MfaVerifyRequest request, HttpServletRequest httpRequest) {
        return authService.verifyMfa(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Восстановление пароля по почте (Р-144): включено ли и его сроки — для формы входа; отвечает и выключенное.
    @GetMapping("/password-reset/config")
    public PasswordResetConfigResponse passwordResetConfig() {
        return passwordReset.config();
    }

    // Всегда 202 без тела: ответ не различает существующий логин, его роль и лимит.
    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestPasswordReset(@Valid @RequestBody PasswordResetRequest request, HttpServletRequest httpRequest) {
        authService.requestPasswordReset(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Лимит и локаут — как у входа: неверный код считается неудачей. Сессии не выдаёт: дальше — обычный вход.
    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest request,
                                     HttpServletRequest httpRequest) {
        authService.confirmPasswordReset(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    @PostMapping("/refresh")
    public LoginResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request);
    }

    // Всегда 204 (AuthService.logout); нет тела — как неизвестный токен.
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody(required = false) LogoutRequest request) {
        authService.logout(request);
    }
}
