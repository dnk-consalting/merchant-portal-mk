package az.millikart.auth.service;

import az.millikart.auth.domain.MfaChallenge;
import az.millikart.auth.domain.PasswordResetToken;
import az.millikart.auth.domain.RefreshToken;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.ChangePasswordRequest;
import az.millikart.auth.dto.LoginRequest;
import az.millikart.auth.dto.LoginResponse;
import az.millikart.auth.dto.LogoutRequest;
import az.millikart.auth.dto.MfaBackupCodesResponse;
import az.millikart.auth.dto.MfaBackupCodesStatus;
import az.millikart.auth.dto.MfaCodeRequest;
import az.millikart.auth.dto.MfaSetupRequest;
import az.millikart.auth.dto.MfaSetupResponse;
import az.millikart.auth.dto.MfaVerifyRequest;
import az.millikart.auth.dto.PasswordResetConfirmRequest;
import az.millikart.auth.dto.PasswordResetRequest;
import az.millikart.auth.dto.RefreshRequest;
import az.millikart.auth.exception.AuthErrorCode;
import az.millikart.auth.repository.UserRepository;
import az.millikart.auth.security.BackupCodes;
import az.millikart.auth.security.LoginRateLimiter;
import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditEvent;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.ConflictException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.exception.UnauthorizedException;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    // Маркер мониторинга: ротированный refresh-токен предъявлен вне грейса — копия есть у кого-то ещё.
    static final String REFRESH_TOKEN_REUSE_MARKER = "REFRESH_TOKEN_REUSE";

    // Один текст на любой отказ: клиент не должен узнать, ПОЧЕМУ токен отвергнут.
    private static final String INVALID_REFRESH_TOKEN = "Invalid refresh token";

    private static final String STATUS_ACTIVE = "ACTIVE";

    // Один ответ на «нет пользователя» и «неверный пароль»: иначе эндпоинт перечисляет аккаунты.
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    // Говорится только тому, кто доказал пароль, — поэтому конкретно.
    private static final String ACCOUNT_LOCKED_PREFIX = "Account is locked due to multiple failed login attempts. ";

    // Статус не называется намеренно: «заблокирован» или «удалён» — сведения для администратора.
    private static final String ACCOUNT_NOT_ACTIVE = "Account is not active. Please contact your administrator.";

    // Шаг входа неизвестен, истёк или израсходован (Р-141): клиент начинает вход заново, с пароля.
    private static final String INVALID_SIGN_IN_STEP = "Sign-in step is invalid or expired. Sign in again.";
    private static final String INVALID_CODE = "Invalid code";

    // Одна причина на любую негодную ссылку (Р-144): держатель ссылки не узнаёт, истекла она, израсходована или
    // учётка больше не подходит.
    private static final String INVALID_RESET_LINK = "The password reset link is invalid or expired. Request a new one.";

    // Хэш случайной строки, которую никто не знает: на несуществующем логине matches тратит столько же, сколько
    // на настоящем, иначе неизвестный логин выдают часы. Считается при старте тем же кодировщиком, поэтому
    // стоимость всегда совпадает с настоящими хэшами — константа разошлась бы с mp.security.bcrypt-strength.
    private final String absentUserPasswordHash;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final RefreshTokenService refreshTokenService;
    private final LoginRateLimiter rateLimiter;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final PasswordHistoryService passwordHistory;
    private final MfaService mfaService;
    private final PasswordResetService passwordReset;
    private final PasswordResetMailer passwordResetMailer;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtProvider jwtProvider,
                       RefreshTokenService refreshTokenService,
                       LoginRateLimiter rateLimiter,
                       AuditLogService auditLogService,
                       ApplicationEventPublisher eventPublisher,
                       PasswordHistoryService passwordHistory,
                       MfaService mfaService,
                       PasswordResetService passwordReset,
                       PasswordResetMailer passwordResetMailer) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtProvider = jwtProvider;
        this.refreshTokenService = refreshTokenService;
        this.rateLimiter = rateLimiter;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.passwordHistory = passwordHistory;
        this.mfaService = mfaService;
        this.passwordReset = passwordReset;
        this.passwordResetMailer = passwordResetMailer;
        this.absentUserPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse login(LoginRequest request, String clientIp) {
        Instant now = Instant.now();
        User user = authenticate(request.username(), request.password(), clientIp, now);

        // Пароль верен, но задан не владельцем (PCI DSS 8.3.5, Р-100): сессии нет, пока он его не сменит.
        if (user.isPasswordChangeRequired()) {
            auditLogService.logDenied(AuditEntity.AUTH, user.getUsername(), AuditAction.LOGIN, user.getUsername(),
                    user.getCompanyId(), "Login held: the password must be changed first");
            log.info("Login held for user ID {}: the password must be changed first", user.getId());
            return LoginResponse.passwordChangeRequired(user.getRole());
        }
        return afterPassword(user, now);
    }

    // Смена пароля без сессии: вход по текущему паролю (лимит, локаут, статус), затем новый пароль и
    // сессия (Р-100) — или шаг второго фактора (Р-141).
    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse changePassword(ChangePasswordRequest request, String clientIp) {
        Instant now = Instant.now();
        User user = authenticate(request.username(), request.currentPassword(), clientIp, now);
        // Не повторяет ни один из четырёх последних (PCI DSS 8.3.7, Р-102); текущий уходит в историю.
        passwordHistory.requireNotRecent(user, request.newPassword());
        passwordHistory.rememberCurrent(user, now);
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.setPasswordChangeRequired(false);
        userRepository.save(user);
        int revoked = refreshTokenService.revokeAllForUser(user.getId(), now);
        mfaService.forgetChallengesOf(user.getId());
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.USER, user.getId().toString(), AuditAction.PASSWORD_CHANGE,
                user.getUsername(), user.getCompanyId(), "Password changed by its owner at sign-in"));
        log.info("User ID {} changed the password at sign-in: {} refresh token(s) revoked", user.getId(), revoked);
        return afterPassword(user, now);
    }

    // Запрос ссылки восстановления (Р-144). Вызывающий всегда получает один и тот же 202: ни логин, ни его роль,
    // ни лимит ответ не выдаёт. Письмо уходит после коммита в своём потоке — время ответа SMTP не ждёт.
    @Transactional
    public void requestPasswordReset(PasswordResetRequest request, String clientIp) {
        passwordReset.requireActive();
        Instant now = Instant.now();
        String login = request.username().trim().toLowerCase();

        int fromAddress = passwordReset.countRequestFrom(clientIp);
        if (fromAddress > passwordReset.getAddressLimit()) {
            if (fromAddress == passwordReset.getAddressLimit() + 1) {
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.RATE_LIMIT, login, null,
                        "Address reached the password reset request limit; further requests ignored for the window");
            }
            log.warn("Password reset request for {} ignored: address {} is over the request limit", login, clientIp);
            return;
        }
        if (!passwordReset.claimLogin(login)) {
            log.info("Password reset request for {} ignored: an email was requested less than the resend interval ago",
                    login);
            return;
        }

        User user = userRepository.findByUsername(login).orElse(null);
        String refusal = resetRefusal(user);
        if (refusal != null) {
            auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.PASSWORD_RESET_REQUEST, login,
                    user != null ? user.getCompanyId() : null, "Reset link not sent: " + refusal);
            log.info("Password reset link for {} not sent: {}", login, refusal);
            return;
        }

        PasswordResetService.IssuedLink link = passwordReset.issue(user.getId(), now);
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.AUTH, login, AuditAction.PASSWORD_RESET_REQUEST, login,
                user.getCompanyId(), "Reset link issued, valid for " + passwordReset.getLinkTtl().toMinutes()
                        + " minutes; email queued"));
        log.info("Password reset link issued for user ID {}", user.getId());
        afterCommit(() -> passwordResetMailer.sendResetLink(link.tokenId(), login, link.url()));
    }

    // Смена пароля по ссылке и коду второго фактора (Р-144): письмо доказывает владение почтой, код — телефоном.
    // Неверный код — неудача входа, как на шаге входа (Р-141). Код проверяется до истории паролей: иначе держатель
    // одной ссылки узнавал бы, был ли пароль среди прежних.
    @Transactional(noRollbackFor = BusinessException.class)
    public void confirmPasswordReset(PasswordResetConfirmRequest request, String clientIp) {
        passwordReset.requireActive();
        Instant now = Instant.now();
        PasswordResetToken token = passwordReset.findLive(request.token(), now).orElseThrow(() -> {
            log.warn("Password reset refused: unknown, used or expired link");
            return new BusinessException(AuthErrorCode.INVALID_RESET_LINK.name(), INVALID_RESET_LINK);
        });
        String login = userRepository.findUsernameById(token.getUserId())
                .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_RESET_LINK.name(), INVALID_RESET_LINK));

        try (LoginRateLimiter.Attempt ignored = rateLimiter.begin(clientIp, login)) {
            User user = userRepository.findForLoginByUsername(login)
                    .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_RESET_LINK.name(), INVALID_RESET_LINK));
            // Роль, статус и фактор — и при подтверждении: за время жизни ссылки учётка могла перестать подходить.
            String refusal = resetRefusal(user);
            if (refusal != null) {
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.PASSWORD_RESET, login,
                        user.getCompanyId(), "Password reset refused: " + refusal);
                throw new BusinessException(AuthErrorCode.INVALID_RESET_LINK.name(), INVALID_RESET_LINK);
            }
            if (user.getLockoutUntil() != null && user.getLockoutUntil().isAfter(now)) {
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.PASSWORD_RESET, login,
                        user.getCompanyId(), "Password reset refused: account locked until " + user.getLockoutUntil());
                throw accountLocked(user.getLockoutUntil(), now);
            }
            if (user.getLockoutUntil() != null) {
                user.setLockoutUntil(null);
                user.setFailedLoginAttempts(0);
            }

            boolean backup = !isTotpCode(request.code());
            Optional<UUID> backupCode = backup ? mfaService.matchingBackupCode(user.getId(), request.code())
                    : Optional.empty();
            OptionalLong step = backup ? OptionalLong.empty() : mfaService.acceptedStep(user, request.code(), now);
            if (backupCode.isEmpty() && step.isEmpty()) {
                String what = backup ? "backup code" : "second-factor code";
                registerFailedAttempt(user, login, clientIp, false, now, what);
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.PASSWORD_RESET, login,
                        user.getCompanyId(), "Password reset refused: wrong " + what);
                throw new BusinessException(AuthErrorCode.INVALID_CODE.name(), INVALID_CODE);
            }
            // Принятый код из приложения не принимается второй раз, даже если пароль ниже отвергнут.
            step.ifPresent(user::setMfaLastStep);

            passwordHistory.requireNotRecent(user, request.newPassword());
            if (!passwordReset.consume(token.getId(), now)) {
                log.warn("Password reset of user ID {} refused: its link was used by a concurrent request", user.getId());
                throw new BusinessException(AuthErrorCode.INVALID_RESET_LINK.name(), INVALID_RESET_LINK);
            }
            if (backupCode.isPresent() && !mfaService.useBackupCode(backupCode.get(), now)) {
                log.warn("Backup code of user ID {} was used by a concurrent request", user.getId());
                throw new BusinessException(AuthErrorCode.INVALID_CODE.name(), INVALID_CODE);
            }

            passwordHistory.rememberCurrent(user, now);
            user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
            user.setPasswordChangeRequired(false);
            userRepository.save(user);
            clearFailures(user, clientIp, login);
            passwordReset.voidAllOf(user.getId(), now);
            int revoked = refreshTokenService.revokeAllForUser(user.getId(), now);
            mfaService.forgetChallengesOf(user.getId());
            eventPublisher.publishEvent(AuditEvent.of(AuditEntity.USER, user.getId().toString(),
                    AuditAction.PASSWORD_RESET, login, user.getCompanyId(),
                    "Password reset by its owner with an emailed link and " + (backup ? "a backup code" : "the authenticator code")
                            + "; " + revoked + " session token(s) revoked"));
            log.info("User ID {} reset the password by email: {} refresh token(s) revoked", user.getId(), revoked);
            afterCommit(() -> passwordResetMailer.sendPasswordChanged(login));
        }
    }

    // Почему учётке не положено восстановление по почте; null — положено. Пароль администратора сбрасывает только
    // другой администратор (решение заказчика, Р-144); без второго фактора письмо было бы единственной проверкой.
    private static String resetRefusal(User user) {
        if (user == null) {
            return "no such account";
        }
        if (!STATUS_ACTIVE.equals(user.getStatus())) {
            return "account status " + user.getStatus();
        }
        Optional<Role> role = Role.fromValue(user.getRole());
        if (role.isEmpty()) {
            return "unrecognised role";
        }
        if (role.get() == Role.SYSTEM_ADMIN) {
            return "system administrators are reset only by another administrator";
        }
        if (user.getMfaEnabledAt() == null || user.getMfaSecret() == null) {
            return "second factor not set up";
        }
        return null;
    }

    // Письмо — только после коммита: откатившаяся транзакция не должна оставить у пользователя ссылку.
    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    // Пароль доказан: сессия — сразу или после кода второго фактора (PCI DSS 8.4.2, Р-141).
    private LoginResponse afterPassword(User user, Instant now) {
        if (!mfaService.isEnabled()) {
            return startSession(user, now, null);
        }
        String mfaToken = mfaService.issueChallenge(user.getId(), now);
        boolean setupRequired = user.getMfaEnabledAt() == null;
        log.info("Password accepted for user ID {}; second factor {}", user.getId(),
                setupRequired ? "set-up required" : "code required");
        return LoginResponse.secondFactorRequired(user.getRole(), mfaToken, setupRequired);
    }

    // Подключение при входе (Р-141): новый неподтверждённый секрет. Подключённый фактор заново не выдаётся —
    // знающий пароль не подменил бы телефон владельца; новый секрет — только после сброса администратором.
    @Transactional
    public MfaSetupResponse setupMfa(MfaSetupRequest request) {
        requireMfaEnabled();
        Instant now = Instant.now();
        MfaChallenge challenge = liveChallenge(request.mfaToken(), now);
        User user = userRepository.findById(challenge.getUserId())
                .filter(found -> STATUS_ACTIVE.equals(found.getStatus()) && !found.isPasswordChangeRequired())
                .orElseThrow(() -> {
                    log.warn("Second-factor set-up refused: user {} is not active or must change the password",
                            challenge.getUserId());
                    return new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP);
                });
        if (user.getMfaEnabledAt() != null) {
            log.warn("Second-factor set-up refused: user ID {} has it set up already", user.getId());
            throw new ConflictException("The second factor is already set up");
        }
        MfaService.Enrollment enrollment = mfaService.startEnrollment(user);
        userRepository.save(user);
        log.info("Second-factor set-up started for user ID {}", user.getId());
        return new MfaSetupResponse(enrollment.secret(), enrollment.otpauthUri());
    }

    // Код второго фактора (Р-141). Неверный — в тот же счётчик и лимит адреса, что пароль; принятый снимает
    // неудачи, первый принятый подтверждает подключение. Лимит и замок строки — как у пароля (Р-118).
    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse verifyMfa(MfaVerifyRequest request, String clientIp) {
        requireMfaEnabled();
        Instant now = Instant.now();
        MfaChallenge challenge = liveChallenge(request.mfaToken(), now);
        String login = userRepository.findUsernameById(challenge.getUserId())
                .orElseThrow(() -> new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP));

        try (LoginRateLimiter.Attempt ignored = rateLimiter.begin(clientIp, login)) {
            User user = userRepository.findForLoginByUsername(login)
                    .orElseThrow(() -> new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP));
            // Пароль сбросили после шага: его вход принадлежит старому паролю.
            if (user.isPasswordChangeRequired()) {
                log.warn("Second-factor code refused: user ID {} must change the password", user.getId());
                throw new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP);
            }
            if (!STATUS_ACTIVE.equals(user.getStatus())) {
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.LOGIN, login, user.getCompanyId(),
                        "Login refused: account status " + user.getStatus());
                throw new BusinessException(AuthErrorCode.ACCOUNT_NOT_ACTIVE.name(), ACCOUNT_NOT_ACTIVE);
            }
            if (user.getLockoutUntil() != null && user.getLockoutUntil().isAfter(now)) {
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.LOGIN, login, user.getCompanyId(),
                        "Login refused: account locked until " + user.getLockoutUntil());
                throw accountLocked(user.getLockoutUntil(), now);
            }
            if (user.getLockoutUntil() != null) {
                // Локаут истёк: попытка ниже считается с нуля, как у пароля.
                user.setLockoutUntil(null);
                user.setFailedLoginAttempts(0);
            }
            if (user.getMfaSecret() == null) {
                throw new BusinessException(AuthErrorCode.MFA_NOT_SET_UP.name(), "Set up the second factor first");
            }

            // Не 6 цифр — резервный код (Р-142); им подключение не завершить: до него кодов нет.
            if (!isTotpCode(request.code())) {
                return verifyBackupCode(user, challenge, request.code(), clientIp, now);
            }
            OptionalLong step = mfaService.acceptedStep(user, request.code(), now);
            if (step.isEmpty()) {
                throw refusedCode(user, clientIp, now, "Login refused: wrong second-factor code");
            }
            consumeStep(challenge, user, now);

            user.setMfaLastStep(step.getAsLong());
            boolean enrolled = user.getMfaEnabledAt() == null;
            if (enrolled) {
                user.setMfaEnabledAt(now);
                eventPublisher.publishEvent(AuditEvent.of(AuditEntity.USER, user.getId().toString(),
                        AuditAction.MFA_ENROLL, login, user.getCompanyId(), "Second factor set up by its owner at sign-in"));
                log.info("User ID {} set up the second factor", user.getId());
            }
            clearFailures(user, clientIp, login);
            LoginResponse response = startSession(user, now, "second factor verified");
            // Резервные коды — вместе с подключением, один раз (Р-142).
            return enrolled ? response.withBackupCodes(mfaService.issueBackupCodes(user.getId(), now)) : response;
        }
    }

    // Вход резервным кодом (Р-142): код гаснет, неверный — та же неудача, что неверный код из приложения.
    private LoginResponse verifyBackupCode(User user, MfaChallenge challenge, String code, String clientIp, Instant now) {
        Optional<UUID> backupCode = user.getMfaEnabledAt() == null
                ? Optional.empty()
                : mfaService.matchingBackupCode(user.getId(), code);
        if (backupCode.isEmpty()) {
            throw refusedCode(user, clientIp, now, "Login refused: wrong backup code");
        }
        consumeStep(challenge, user, now);
        if (!mfaService.useBackupCode(backupCode.get(), now)) {
            log.warn("Backup code of user ID {} was used by a concurrent sign-in", user.getId());
            throw new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP);
        }
        clearFailures(user, clientIp, user.getUsername());
        long left = mfaService.backupCodesLeft(user.getId());
        log.info("User ID {} signed in with a backup code; {} left", user.getId(), left);
        return startSession(user, now, "second factor verified with a backup code, " + left + " left")
                .withBackupCodesLeft(left);
    }

    private static boolean isTotpCode(String code) {
        return code != null && code.length() == 6 && code.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    // Неверный код — неудача входа в общем счётчике и лимите адреса (Р-141); отказ всегда один и тот же.
    private BusinessException refusedCode(User user, String clientIp, Instant now, String details) {
        registerFailedAttempt(user, user.getUsername(), clientIp, false, now, "second-factor code");
        auditLogService.logDenied(AuditEntity.AUTH, user.getUsername(), AuditAction.LOGIN, user.getUsername(),
                user.getCompanyId(), details);
        return new BusinessException(AuthErrorCode.INVALID_CODE.name(), INVALID_CODE);
    }

    private void consumeStep(MfaChallenge challenge, User user, Instant now) {
        if (!mfaService.consumeChallenge(challenge.getId(), now)) {
            log.warn("Second-factor code of user ID {} accepted, but its sign-in step is already used or expired",
                    user.getId());
            throw new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP);
        }
    }

    // Второй фактор вошедшего пользователя — для «Настроек» (Р-142).
    @Transactional(readOnly = true)
    public MfaBackupCodesStatus backupCodesStatus(UserPrincipal principal) {
        User user = currentUser(principal);
        boolean enabled = user.getMfaEnabledAt() != null;
        return new MfaBackupCodesStatus(enabled, enabled ? mfaService.backupCodesLeft(user.getId()) : 0);
    }

    // Новый набор резервных кодов (Р-142) — только по свежему коду из приложения: коды получает тот, у кого
    // телефон, а не тот, кто завладел сессией. Неверный код — неудача входа, как на шаге входа (Р-141).
    @Transactional(noRollbackFor = BusinessException.class)
    public MfaBackupCodesResponse regenerateBackupCodes(MfaCodeRequest request, UserPrincipal principal, String clientIp) {
        requireMfaEnabled();
        Instant now = Instant.now();
        String login = currentUser(principal).getUsername();
        try (LoginRateLimiter.Attempt ignored = rateLimiter.begin(clientIp, login)) {
            User user = userRepository.findForLoginByUsername(login)
                    .orElseThrow(() -> new InvalidStateException("Access denied"));
            if (user.getMfaEnabledAt() == null) {
                throw new BusinessException("The second factor is not set up");
            }
            if (user.getLockoutUntil() != null && user.getLockoutUntil().isAfter(now)) {
                throw accountLocked(user.getLockoutUntil(), now);
            }
            OptionalLong step = mfaService.acceptedStep(user, request.code(), now);
            if (step.isEmpty()) {
                registerFailedAttempt(user, login, clientIp, false, now, "second-factor code");
                auditLogService.logDenied(AuditEntity.USER, user.getId().toString(), AuditAction.MFA_BACKUP_CODES,
                        login, user.getCompanyId(), "New backup codes refused: wrong second-factor code");
                throw new BusinessException(AuthErrorCode.INVALID_CODE.name(), INVALID_CODE);
            }
            user.setMfaLastStep(step.getAsLong());
            clearFailures(user, clientIp, login);
            List<String> codes = mfaService.issueBackupCodes(user.getId(), now);
            eventPublisher.publishEvent(AuditEvent.of(AuditEntity.USER, user.getId().toString(),
                    AuditAction.MFA_BACKUP_CODES, login, user.getCompanyId(),
                    "New backup codes issued to their owner; the previous ones are void"));
            log.info("User ID {} issued new backup codes", user.getId());
            return new MfaBackupCodesResponse(codes);
        }
    }

    // Вошедший пользователь — по userId токена; учётка не ACTIVE — 403, как у прочих действий над собой.
    private User currentUser(UserPrincipal principal) {
        UUID userId;
        try {
            userId = UUID.fromString(String.valueOf(UserPrincipal.getUserId(principal)));
        } catch (IllegalArgumentException e) {
            throw new InvalidStateException("Access denied");
        }
        return userRepository.findById(userId)
                .filter(user -> STATUS_ACTIVE.equals(user.getStatus()))
                .orElseThrow(() -> new InvalidStateException("Access denied"));
    }

    private void requireMfaEnabled() {
        if (!mfaService.isEnabled()) {
            throw new BusinessException("The second factor is not enabled");
        }
    }

    private MfaChallenge liveChallenge(String rawToken, Instant now) {
        return mfaService.findLiveChallenge(rawToken, now).orElseThrow(() -> {
            log.warn("Second-factor step refused: unknown, used or expired sign-in step");
            return new UnauthorizedException(AuthErrorCode.INVALID_SIGN_IN_STEP.name(), INVALID_SIGN_IN_STEP);
        });
    }

    // Порядок проверок — свойство безопасности: лимит адреса до базы и BCrypt, затем пользователь
    // (неизвестный — сравнение с хэшем-заглушкой), затем пароль. Неизвестный логин и неверный пароль
    // отвечают одинаково; остаточная утечка принята (AGENTS.md §10).
    private User authenticate(String username, String password, String clientIp, Instant now) {
        String cleanEmail = username != null ? username.trim().toLowerCase() : "";
        try (LoginRateLimiter.Attempt ignored = rateLimiter.begin(clientIp, cleanEmail)) {
            log.info("Login attempt for {}", cleanEmail);

            User user = userRepository.findForLoginByUsername(cleanEmail).orElse(null);
            if (user == null) {
                passwordEncoder.matches(password, absentUserPasswordHash);
                recordAddressFailure(clientIp, cleanEmail);
                // В журнал — категория отказа, не пароль; cleanEmail — недоверенный ввод, его обрезает
                // AuditLogService.
                auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.LOGIN, cleanEmail, null,
                        "Login refused: no such account");
                log.warn("Login failed: username {} not found", cleanEmail);
                throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS.name(), INVALID_CREDENTIALS);
            }

            boolean lockedOut = user.getLockoutUntil() != null && user.getLockoutUntil().isAfter(now);
            if (!lockedOut && user.getLockoutUntil() != null) {
                // Локаут истёк: попытка ниже считается с нуля.
                log.info("Account lockout expired for username {}. Resetting lockout state.", cleanEmail);
                user.setLockoutUntil(null);
                user.setFailedLoginAttempts(0);
            }

            if (!passwordEncoder.matches(password, user.getPasswordHash())) {
                registerFailedAttempt(user, cleanEmail, clientIp, lockedOut, now, "password");
                auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.LOGIN, cleanEmail, user.getCompanyId(),
                        "Login refused: wrong password");
                throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS.name(), INVALID_CREDENTIALS);
            }

            // Пароль верен: ответы ниже идут владельцу аккаунта и могут быть точными.
            if (lockedOut) {
                log.warn("Login blocked: account {} is locked until {}", cleanEmail, user.getLockoutUntil());
                auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.LOGIN, cleanEmail, user.getCompanyId(),
                        "Login refused: account locked until " + user.getLockoutUntil());
                throw accountLocked(user.getLockoutUntil(), now);
            }
            if (!STATUS_ACTIVE.equals(user.getStatus())) {
                log.warn("Login blocked: account {} is in status {}", cleanEmail, user.getStatus());
                auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.LOGIN, cleanEmail, user.getCompanyId(),
                        "Login refused: account status " + user.getStatus());
                throw new BusinessException(AuthErrorCode.ACCOUNT_NOT_ACTIVE.name(), ACCOUNT_NOT_ACTIVE);
            }

            // Со вторым фактором неудачи снимает только принятый код: иначе верный пароль между неверными кодами
            // обнулял бы счётчик, и коды перебирались бы без конца (Р-141).
            if (!mfaService.isEnabled()) {
                clearFailures(user, clientIp, cleanEmail);
            }
            return user;
        }
    }

    private void clearFailures(User user, String clientIp, String cleanEmail) {
        if ((user.getFailedLoginAttempts() != null && user.getFailedLoginAttempts() > 0) || user.getLockoutUntil() != null) {
            user.setFailedLoginAttempts(0);
            user.setLockoutUntil(null);
            userRepository.save(user);
        }
        rateLimiter.clearFailuresOf(clientIp, cleanEmail);
    }

    // secondFactorNote — чем подтверждён второй фактор, в журнал входа; null — вход без него.
    private LoginResponse startSession(User user, Instant now, String secondFactorNote) {
        // Вход — активность учётки: отсчёт 90 дней до автоблокировки начинается заново (Р-101).
        user.setLastActivityAt(now);
        userRepository.save(user);
        // Вход начинает новое семейство ротации и отсчёт предельного срока сессии (Р-140).
        LoginResponse response = issuePair(user, UUID.randomUUID(), now, now);
        // Успех пишется наравне с отказами (PCI DSS 10.2). entityId — логин, как у всех AUTH-записей:
        // успех и отказы одного аккаунта находит один фильтр (P3-2).
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.AUTH, user.getUsername(), AuditAction.LOGIN,
                user.getUsername(), user.getCompanyId(), "Login successful, role " + user.getRole()
                        + (secondFactorNote != null ? ", " + secondFactorNote : "")));
        log.info("Login successful for user ID: {}, role: {}, companyId: {}",
                user.getId(), user.getRole(), user.getCompanyId());
        return response;
    }

    // Неудача считается против адреса всегда, против аккаунта — только вне локаута: иначе любой
    // стучащий держит чужой аккаунт заблокированным, а 30 минут идут не от шестой неудачи (Р-28).
    private void registerFailedAttempt(User user, String cleanEmail, String clientIp, boolean lockedOut, Instant now,
                                       String what) {
        recordAddressFailure(clientIp, cleanEmail);

        if (lockedOut) {
            log.warn("Login failed: incorrect {} for username {}, already locked until {}",
                    what, cleanEmail, user.getLockoutUntil());
            return;
        }

        int attempts = (user.getFailedLoginAttempts() != null ? user.getFailedLoginAttempts() : 0) + 1;
        user.setFailedLoginAttempts(attempts);

        // Шесть неудач, тридцать минут: PCI-DSS 8.3.4 (Р-28). Не подкручивать.
        if (attempts >= 6) {
            user.setLockoutUntil(now.plus(30, ChronoUnit.MINUTES));
            auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.LOCKOUT, cleanEmail, user.getCompanyId(),
                    "Account locked until " + user.getLockoutUntil() + " after " + attempts + " failed attempts");
            log.warn("Account {} locked for 30 minutes due to 6 failed login attempts (PCI-DSS 8.3.4)", cleanEmail);
        } else {
            log.warn("Login failed: incorrect {} for username {}. Failed attempts: {}/6", what, cleanEmail, attempts);
        }

        userRepository.save(user);
    }

    // Журнал — один раз за окно, а не на каждую отбитую попытку: иначе защита стала бы усилителем
    // нагрузки. entityId — логин, адрес уже в client_ip.
    private void recordAddressFailure(String clientIp, String cleanEmail) {
        if (rateLimiter.recordFailure(clientIp, cleanEmail)) {
            auditLogService.logDenied(AuditEntity.AUTH, cleanEmail, AuditAction.RATE_LIMIT, cleanEmail, null,
                    "Address reached the failed-login limit; further attempts refused for the window");
        }
    }

    // Округление вверх: никогда не «попробуйте прямо сейчас».
    // Остаток блокировки — ещё и в Retry-After: экран переводит фразу, а минуты показывает отдельно (Р-145).
    private static BusinessException accountLocked(Instant lockoutUntil, Instant now) {
        return new BusinessException(AuthErrorCode.ACCOUNT_LOCKED.name(),
                ACCOUNT_LOCKED_PREFIX + tryAgainIn(lockoutUntil, now), Duration.between(now, lockoutUntil));
    }

    private static String tryAgainIn(Instant lockoutUntil, Instant now) {
        long minutes = Math.max(1, (Duration.between(now, lockoutUntil).getSeconds() + 59) / 60);
        return "Please try again in " + minutes + (minutes == 1 ? " minute." : " minutes.");
    }

    // Любой отказ — один 401 с одним текстом. Повтор токена и неактивный пользователь отзывают
    // семейство, и отзыв обязан пережить 401 — отсюда noRollbackFor.
    @Transactional(noRollbackFor = UnauthorizedException.class)
    public LoginResponse refresh(RefreshRequest request) {
        Instant now = Instant.now();

        RefreshToken stored = refreshTokenService.find(request.refreshToken())
                .orElseThrow(() -> {
                    log.warn("Refresh refused: unknown token");
                    return new UnauthorizedException(INVALID_REFRESH_TOKEN);
                });

        // Предельный срок сессии от входа (Р-140): работающий пользователь не продлевает её бесконечно. Срок
        // токена и так урезан к концу сессии; проверка — на случай уменьшенного auth.refresh.max-session.
        Instant sessionEndsAt = refreshTokenService.sessionEndOf(stored.getSessionStartedAt());
        if (!now.isBefore(sessionEndsAt)) {
            log.info("Refresh refused: the session of user {} (family {}) started at {} reached its maximum length {}",
                    stored.getUserId(), stored.getFamilyId(), stored.getSessionStartedAt(),
                    refreshTokenService.getMaxSession());
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }

        if (stored.isExpiredAt(now)) {
            log.warn("Refresh refused: token of user {} expired at {}", stored.getUserId(), stored.getExpiresAt());
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }

        // Отозванный токен = мёртвое семейство. Проверка до грейса: предшественник, предъявленный в
        // грейсе после выхода, не воскрешает сессию. Повтор вне грейса и здесь поднимает тревогу.
        if (stored.isRevoked()) {
            if (stored.isRotated() && isBeyondGrace(stored, now)) {
                log.error("{}: rotated refresh token of user {} reused {} after rotation, family {} already revoked at {}",
                        REFRESH_TOKEN_REUSE_MARKER, stored.getUserId(), Duration.between(stored.getRotatedAt(), now),
                        stored.getFamilyId(), stored.getRevokedAt());
            } else {
                log.warn("Refresh refused: token of user {} belongs to family {} revoked at {}",
                        stored.getUserId(), stored.getFamilyId(), stored.getRevokedAt());
            }
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }

        // Ротированный токен в грейсе — гонка двух вкладок, второй обслуживается как первый; вне
        // грейса — повтор украденного токена, семейство гасится целиком.
        if (stored.isRotated()) {
            Duration sinceRotation = Duration.between(stored.getRotatedAt(), now);
            if (isBeyondGrace(stored, now)) {
                int revoked = refreshTokenService.revokeFamily(stored.getFamilyId(), now);
                // Синхронно: запись о краже не должна зависеть от транзакции, которая кончится 401.
                // Токена в записи нет — только id семейства.
                String login = loginOf(stored.getUserId());
                auditLogService.logDenied(AuditEntity.AUTH, login, AuditAction.TOKEN_REUSE,
                        login, null,
                        "Rotated refresh token reused " + sinceRotation + " after rotation; revoked "
                                + revoked + " token(s) of family " + stored.getFamilyId());
                log.error("{}: rotated refresh token of user {} reused {} after rotation (grace {}); "
                                + "revoked {} token(s) of family {}",
                        REFRESH_TOKEN_REUSE_MARKER, stored.getUserId(), sinceRotation,
                        refreshTokenService.getRotationGrace(), revoked, stored.getFamilyId());
                throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
            }
            log.info("Refresh within grace window ({} after rotation) for user {} — serving as a concurrent-tab race",
                    sinceRotation, stored.getUserId());
        }

        // Подстраховка: блокировка в UserService гасит токены сама, но refresh не-ACTIVE пользователя
        // тоже уносит семейство.
        User user = userRepository.findById(stored.getUserId()).orElse(null);
        if (user == null || !STATUS_ACTIVE.equals(user.getStatus())) {
            refreshTokenService.revokeFamily(stored.getFamilyId(), now);
            log.warn("Refresh refused: user {} is {}; family {} revoked",
                    stored.getUserId(), user == null ? "missing" : user.getStatus(), stored.getFamilyId());
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }
        // Пароль сбросил администратор: сессия со старым не продлевается (Р-100). Подстраховка — сброс
        // гасит токены сам.
        if (user.isPasswordChangeRequired()) {
            refreshTokenService.revokeFamily(stored.getFamilyId(), now);
            log.warn("Refresh refused: user {} must change the password; family {} revoked",
                    stored.getUserId(), stored.getFamilyId());
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }

        // Условный UPDATE, а не save прочитанной сущности: save затёр бы параллельный отзыв и выдал
        // наследника мёртвого семейства. rotated_at — время первой ротации: повтор в грейсе окно не двигает.
        if (!refreshTokenService.markRotated(stored.getId(), now)) {
            log.warn("Refresh refused: token of user {} was revoked while the refresh was in flight (family {})",
                    stored.getUserId(), stored.getFamilyId());
            throw new UnauthorizedException(INVALID_REFRESH_TOKEN);
        }
        // Работа без нового входа — тоже активность (Р-101); писать чаще раза в сутки незачем.
        if (user.getLastActivityAt() == null || user.getLastActivityAt().isBefore(now.minus(Duration.ofDays(1)))) {
            user.setLastActivityAt(now);
            userRepository.save(user);
        }
        LoginResponse response = issuePair(user, stored.getFamilyId(), stored.getSessionStartedAt(), now);
        log.info("Refresh successful for user ID: {}, family {}", user.getId(), stored.getFamilyId());
        return response;
    }

    // Гасит всё семейство. Неизвестный токен отвечает как живой, иначе эндпоинт — оракул
    // существования токенов. Access-токен живёт до срока: чёрного списка нет намеренно (P1-13).
    @Transactional
    public void logout(LogoutRequest request) {
        Instant now = Instant.now();
        refreshTokenService.find(request == null ? null : request.refreshToken()).ifPresentOrElse(
                stored -> {
                    int revoked = refreshTokenService.revokeFamily(stored.getFamilyId(), now);
                    log.info("Logout: user {} family {} — {} token(s) revoked", stored.getUserId(), stored.getFamilyId(), revoked);
                    // Только если вызов закончил сессию: иначе журнал наполнит LOGOUT-мусором любой
                    // прохожий. Событием — запись появится, только если отзыв закоммитился (P3-2).
                    if (revoked > 0) {
                        User user = userRepository.findById(stored.getUserId()).orElse(null);
                        String login = user != null ? user.getUsername() : stored.getUserId().toString();
                        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.AUTH, login,
                                AuditAction.LOGOUT, login, user != null ? user.getCompanyId() : null,
                                "Logout: revoked " + revoked + " token(s) of family " + stored.getFamilyId()));
                    }
                },
                () -> log.info("Logout with unknown or absent refresh token — nothing to revoke"));
    }

    // У AUTH-записей entityId — логин (P3-2).
    private String loginOf(UUID userId) {
        return userRepository.findById(userId).map(User::getUsername).orElse(userId.toString());
    }

    private boolean isBeyondGrace(RefreshToken stored, Instant now) {
        return Duration.between(stored.getRotatedAt(), now).compareTo(refreshTokenService.getRotationGrace()) > 0;
    }

    // Последний access-токен сессии живёт свои 15 минут и после её конца: чёрного списка нет (AGENTS.md §5.4).
    private LoginResponse issuePair(User user, UUID familyId, Instant sessionStartedAt, Instant now) {
        String accessToken = jwtProvider.generateToken(
                user.getId().toString(),
                user.getUsername(),
                user.getRole(),
                user.getCompanyId(),
                user.isDmsLinksAllowed()
        );
        RefreshTokenService.IssuedRefreshToken refresh = refreshTokenService.issue(user.getId(), familyId,
                sessionStartedAt, now);
        return new LoginResponse(
                accessToken,
                jwtProvider.getExpirationMs() / 1000,
                user.getRole(),
                refresh.token(),
                Duration.between(now, refresh.expiresAt()).toSeconds(),
                Duration.between(now, refresh.sessionEndsAt()).toSeconds(),
                false,
                false,
                false,
                null,
                null,
                null
        );
    }
}
