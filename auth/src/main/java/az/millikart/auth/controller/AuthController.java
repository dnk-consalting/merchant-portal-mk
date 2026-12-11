package az.millikart.auth.controller;

import az.millikart.auth.dto.ApiTokenRequest;
import az.millikart.auth.dto.ApiTokenResponse;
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
import az.millikart.auth.service.ApiClientTokenService;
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

// Весь контроллер открыт без токена: до входа его нет, а при refresh и logout он мог истечь.
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final TrustedProxies trustedProxies;
    private final PasswordResetService passwordReset;
    private final ApiClientTokenService apiClientTokens;

    public AuthController(AuthService authService, TrustedProxies trustedProxies, PasswordResetService passwordReset,
                          ApiClientTokenService apiClientTokens) {
        this.authService = authService;
        this.trustedProxies = trustedProxies;
        this.passwordReset = passwordReset;
        this.apiClientTokens = apiClientTokens;
    }

    // Адрес брать только через ClientIp: иначе лимит входа обойдут подделкой X-Forwarded-For.
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        return authService.login(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Смена пароля до входа; лимит и блокировка как у входа.
    @PostMapping("/change-password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest request, HttpServletRequest httpRequest) {
        return authService.changePassword(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Токен шага выдают /login и /change-password после верного пароля.
    @PostMapping("/mfa/setup")
    public MfaSetupResponse setupMfa(@Valid @RequestBody MfaSetupRequest request) {
        return authService.setupMfa(request);
    }

    // Неверный код считается неудачным входом: лимит и блокировка те же.
    @PostMapping("/mfa/verify")
    public LoginResponse verifyMfa(@Valid @RequestBody MfaVerifyRequest request, HttpServletRequest httpRequest) {
        return authService.verifyMfa(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Отвечает и при выключенном восстановлении: по ответу форма входа решает, показывать ли ссылку.
    @GetMapping("/password-reset/config")
    public PasswordResetConfigResponse passwordResetConfig() {
        return passwordReset.config();
    }

    // Всегда 202 без тела: ответ не должен выдавать логин, его роль и лимит.
    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestPasswordReset(@Valid @RequestBody PasswordResetRequest request, HttpServletRequest httpRequest) {
        authService.requestPasswordReset(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Неверный код считается неудачным входом. Сессию не выдаёт, дальше обычный вход.
    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest request,
                                     HttpServletRequest httpRequest) {
        authService.confirmPasswordReset(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    // Токен клиенту внешнего API: вместо пароля и второго фактора — секрет клиента. Лимит адреса тот же, что у входа.
    @PostMapping("/token")
    public ApiTokenResponse token(@Valid @RequestBody ApiTokenRequest request, HttpServletRequest httpRequest) {
        return apiClientTokens.issue(request, ClientIp.resolve(httpRequest, trustedProxies.addresses()));
    }

    @PostMapping("/refresh")
    public LoginResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request);
    }

    // Всегда 204, даже без тела запроса.
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody(required = false) LogoutRequest request) {
        authService.logout(request);
    }
}
