# Модуль Аутентификации и Авторизации (Auth Service)

> Контракты API сервиса `auth`. Сверено с кодом 29.09.2026. Схема таблиц —
> `../guides/application_description.md` §4, роли и матрица доступа — `../../AGENTS.md` §6, переменные
> окружения — `../guides/deployment_guide.md` §20.1.

## 1. Архитектура и Структура
-   **Стек**: Spring Boot, модуль `auth` Gradle-монорепозитория, порт `8081`.
-   **Связь с другими модулями**:
    -   `auth` отвечает за учётные записи, вход и выдачу JWT токенов пользователей.
    -   `directory` отвечает за компании и терминалы.
    -   `directory`, `pbl` и `ecom` проверяют подпись JWT тем же секретом и читают роль и компанию пользователя из claims.

---

## 2. База данных

Таблицы `auth` — `users` (в том числе право на DMS-ссылки, Р-132, и второй фактор, Р-141), `refresh_tokens`, `password_history`, `user_terminals` (терминалы сотрудника, Р-131), `mfa_challenges` (шаги входа между паролем и кодом, Р-141), `mfa_backup_codes` (резервные коды, Р-142), `password_reset_tokens` (ссылки восстановления пароля, Р-144); схема — `../guides/application_description.md`
§4 (ER — §4.1, миграции — §4.3). Таблицу `companies` `auth` создаёт, если её ещё нет, и читает: существование
компании при создании и переводе пользователя, название — для поиска в списке пользователей. Таблицу
`terminals` (directory) читает: терминал сотрудника должен принадлежать его компании. Журнал пишется
в общий `audit_logs`.

---

## 3. Спецификация JWT Токена

Модуль `auth` подписывает JWT-токен симметричным ключом (`HS256`). Ключ берётся из переменной
окружения `JWT_SECRET` — значения по умолчанию у него нет, и без неё сервис не стартует.
То же значение обязано стоять у `directory`, `pbl` и `ecom`: они проверяют подпись тем же ключом.
Срок — `JWT_EXPIRATION_MS`, по умолчанию 15 минут. Claims токена:

```json
{
  "sub": "user@company.com",
  "userId": "550e8400-e29b-41d4-a716-446655440000",
  "role": "COMPANY_HEAD",
  "companyId": "comp-01",
  "dmsLinks": true,
  "iat": 1787011200,
  "exp": 1787012100
}
```

`companyId` — только у пользователя с компанией; у `SYSTEM_ADMIN` и `AUDITOR` без компании этого claim'а нет.
`dmsLinks` — право создавать DMS-ссылки (Р-132, `users.dms_links_allowed`): по нему `pbl` отказывает в DMS-ссылке
(`pay-by-link.md`); токен без claim'а права не даёт. Роль, компания и право берутся из строки пользователя при
каждом выпуске токена — на входе и на `/refresh`.

---

## 3.1. Первый администратор

Миграции пользователей не заводят. Первый `SYSTEM_ADMIN` создаёт `AdminBootstrapRunner` на одном запуске
`auth` с `AUTH_BOOTSTRAP_ENABLED=true` из `BOOTSTRAP_ADMIN_USERNAME` / `BOOTSTRAP_ADMIN_PASSWORD` и только
на пустой таблице `users`; процедура — `../guides/deployment_guide.md` §20.1, шаг 4.

-   Администратор создаётся с `passwordChangeRequired: true`: первый вход — через смену пароля (§4.1.3, Р-100).
-   В журнал — `USER` / `CREATE` от `system`: `Admin bootstrap created the first SYSTEM_ADMIN <логин>`.
-   Логин не email, пароль не по политике или нет переменных — сервис не стартует.

---

## 4. API Контракты (Эндпоинты `auth`)

Эндпоинты `/api/v1/auth/**` публичны, `/api/v1/users/**` — только с access-токеном (`Authorization: Bearer …`).
Ответ об ошибке — `ErrorResponse { timestamp, status, error, message, path, code }`. `code` есть только у отказов из
таблицы ниже (Р-145): по нему экраны входа и восстановления пароля показывают перевод, `message` остаётся английским
текстом для людей и логов. У отказа без кода поля в ответе нет.

| `code` | Отказ (`message` — в таблицах эндпоинтов) | HTTP |
|:---|:---|:---:|
| `INVALID_CREDENTIALS` | неверный логин или пароль — вход, смена пароля | 400 |
| `ACCOUNT_LOCKED` | учётка в локауте; заголовок `Retry-After` — секунды до конца локаута | 400 |
| `ACCOUNT_NOT_ACTIVE` | статус учётки не `ACTIVE` | 400 |
| `INVALID_CODE` | неверный код второго фактора или резервный | 400 |
| `INVALID_RESET_LINK` | ссылка восстановления негодна | 400 |
| `PASSWORD_RECENTLY_USED` | новый пароль из истории (Р-102) | 400 |
| `TOO_MANY_ATTEMPTS` | лимит адреса или идущая попытка в тот же логин; `Retry-After` | 429 |
| `INVALID_SIGN_IN_STEP` | шаг входа неизвестен, истёк или израсходован | 401 |
| `MFA_NOT_SET_UP` | код прислан до `/mfa/setup` | 400 |

Список кодов — `AuthErrorCode` в `auth` и его зеркало `frontend/src/app/utils/authError.ts`: новый код — в оба места
и в переводы на трёх языках, имя кода не переименовывать. Отказы валидации тела кода не несут: экраны проверяют то же
до запроса.

Общие отказы:

| Код | `message` | Когда |
|:---|:---|:---|
| `401` | `Missing or invalid Authorization header` / `Invalid or expired JWT token` | `/users` без токена или с негодным |
| `400` | `Invalid request payload format or parameter value` | битый JSON или значение не того типа в теле |
| `400` | `Parameter '<имя>' has an invalid value` | `id` в пути не UUID, нечисловой `page` или `size`; значение в ответ не попадает |
| `415` | `Content-Type … is not supported by this endpoint; send application/json` | тело не в JSON |

### 4.1. Вход в систему
-   **Метод**: `POST /api/v1/auth/login`
-   **Тело запроса**:
    ```json
    {
      "username": "user@company.com",
      "password": "secure_password"
    }
    ```
    Логин перед поиском обрезается и приводится к нижнему регистру.
-   **Ответ (200 OK)**:
    ```json
    {
      "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
      "expiresIn": 900,
      "role": "COMPANY_HEAD",
      "refreshToken": "Q2FuJ3QgZ3Vlc3MgbWUsIEknbSByYW5kb20hISEh",
      "refreshExpiresIn": 1200,
      "sessionExpiresIn": 43200,
      "passwordChangeRequired": false,
      "mfaRequired": false,
      "mfaSetupRequired": false,
      "mfaToken": null,
      "backupCodes": null,
      "backupCodesLeft": null
    }
    ```
    -   `expiresIn` — срок access-токена в секундах, из `pbl.security.jwt.expiration-ms` (`JWT_EXPIRATION_MS`),
        по умолчанию 900 (15 минут).
    -   `refreshToken` — непрозрачная случайная строка (32 байта `SecureRandom`, base64url),
        не JWT; в базе хранится только её SHA-256. Одноразовая: каждый `refresh` выдаёт новую и гасит предъявленную.
    -   `refreshExpiresIn` — срок refresh-токена в секундах (`auth.refresh.ttl`, по умолчанию 20 минут, Р-99).
        Срок скользящий: каждый `refresh` выдаёт токен на новые 20 минут, так что это
        граница простоя на сервере (PCI DSS 8.2.8). Фронтенд выходит сам после 15 минут без действий и,
        пока пользователь работает, обновляет пару не реже раза в 5 минут. У конца сессии срок короче:
        токен не живёт дольше неё.
    -   `sessionExpiresIn` — секунд до конца сессии (Р-140): `auth.refresh.max-session`, по умолчанию 12 часов,
        от входа. `refresh` её не продлевает, после конца — `401` (§4.1.1) и новый вход. Последний
        access-токен живёт свои 15 минут и после конца сессии. По этому полю фронтенд объясняет на форме
        входа, почему сессия кончилась.

    Каждый логин начинает новую **цепочку** (`family_id`) — на ноутбуке и на телефоне у одного
    пользователя две независимые сессии; выход из одной не трогает другую. Успешный вход обновляет
    `last_activity_at` (отсчёт до автоблокировки, §4.1.6).
-   **Пароль задал не владелец** (PCI DSS 8.3.5, Р-100) — при создании пользователя, при
    сбросе чужого пароля через `PATCH /users/{id}`, при bootstrap. Верный пароль тогда даёт `200` без
    сессии: `{"token": null, "expiresIn": 0, "role": "COMPANY_EMPLOYEE", "refreshToken": null,
    "refreshExpiresIn": 0, "sessionExpiresIn": 0, "passwordChangeRequired": true}`, в журнале — `AUTH` / `LOGIN` / `DENIED`
    `Login held: the password must be changed first`. Сессию даёт только смена пароля (§4.1.3).
-   **Второй фактор** (PCI DSS 8.4.2, Р-141; `auth.mfa.enabled`, по умолчанию включён, — у всех ролей). Верный
    пароль даёт `200` без сессии: `"token": null`, `"refreshToken": null`, `"mfaRequired": true`, `"mfaToken"` — шаг
    входа на 5 минут, `"mfaSetupRequired": true`, если фактор ещё не подключён. Сессию даёт код по этому шагу
    (§4.1.7); `AUTH` / `LOGIN` / `SUCCESS` пишется после кода. С выключенным фактором — сразу сессия, как выше.
-   **Отказы** — в порядке проверки:

    | Код | `message` | Когда | Журнал |
    |:---|:---|:---|:---|
    | `400` | `Username is required`, `Username must be a valid email address`, `Password is required` | не прошла валидация тела | — |
    | `429` | `Too many login attempts. Please try again later.` | с адреса клиента 10 неудачных попыток за 15 минут (`LOGIN_RATE_LIMIT_*`); заголовок `Retry-After` — секунды до конца окна | — ; `AUTH` / `RATE_LIMIT` пишет неудача, исчерпавшая лимит, — одна запись за окно |
    | `429` | `Too many login attempts. Please try again later.`, `Retry-After: 1` | идущие попытки с адреса вместе с неудачами уже занимают все 10 мест, или в этот логин уже идёт попытка — с любого адреса (Р-118): одинаково для существующего и несуществующего логина | — |
    | `400` | `Invalid username or password` | нет такой учётки **или** неверный пароль — ответ одинаковый | `AUTH` / `LOGIN` / `DENIED`: `Login refused: no such account` или `… wrong password` |
    | `400` | `Account is locked due to multiple failed login attempts. Please try again in N minutes.` | пароль верен, но учётка в локауте | `AUTH` / `LOGIN` / `DENIED`: `Login refused: account locked until …` |
    | `400` | `Account is not active. Please contact your administrator.` | пароль верен, статус не `ACTIVE` | `AUTH` / `LOGIN` / `DENIED`: `Login refused: account status …` |

    Неизвестный логин и неверный пароль считаются в лимит адреса; успешный вход снимает с адреса только
    неудачи своего логина (Р-117): опечатки сотрудника не запирают офис за одним адресом, а перебор чужих
    логинов своим входом не обнулить. Со вторым фактором успешный вход — принятый код (§4.1.7): верный пароль
    неудач не снимает.
    Шесть неудач подряд — неверных паролей и кодов второго фактора вместе — локаут учётки на 30 минут (PCI DSS
    8.3.4, Р-28) и запись `AUTH` / `LOCKOUT`; неверный пароль во время локаута его не продлевает. Лимит адреса и локаут действуют и на
    смену пароля (§4.1.3). Журнал успеха — `AUTH` / `LOGIN` / `SUCCESS` `Login successful, role …`.

### 4.1.1. Обновление пары токенов
-   **Метод**: `POST /api/v1/auth/refresh` — публичный (`/api/v1/auth/**`), заголовок
    `Authorization` не нужен: клиент зовёт его как раз тогда, когда access-токен истёк.
-   **Тело запроса**: `{ "refreshToken": "..." }`
-   **Ответ (200 OK)**: тот же `LoginResponse`, что у логина — новый access-токен и **новый**
    refresh-токен в той же цепочке. Предъявленный токен получает `rotated_at` и больше
    не должен использоваться. Роль и компания в новом access-токене — из текущей строки пользователя.
    Время входа (`session_started_at`) переходит к новому токену: `sessionExpiresIn` убывает (Р-140).
-   **Отказ — всегда `401 { "message": "Invalid refresh token" }`**, без уточнения причины
    (клиенту не сообщается, был ли токен неизвестным, просроченным, отозванным или повторно
    использованным). Причины, в порядке проверки:
    1. хеш токена не найден;
    2. сессия дошла до предельного срока — `session_started_at` + `auth.refresh.max-session` в прошлом (Р-140);
       в лог — `INFO` `… reached its maximum length`, в журнал ничего, как и у простоя. Цепочка не гасится:
       её токены и так истекают к концу сессии;
    3. `expires_at` в прошлом;
    4. цепочка отозвана (`revoked_at` заполнен — logout, блокировка, кража);
    5. токен уже заменён (`rotated_at` заполнен) **и** с момента замены прошло больше
       `auth.refresh.rotation-grace` (10 с). Это **повторное использование**: предыдущий
       владелец уже ушёл дальше, значит, копия есть у кого-то ещё. Гасится **вся цепочка**,
       в лог пишется `ERROR` с маркером **`REFRESH_TOKEN_REUSE`** — по нему настраивается
       мониторинг, в журнал — `AUTH` / `TOKEN_REUSE` / `DENIED` `Rotated refresh token reused … revoked N
       token(s) of family …`. Тот же повтор **внутри** окна — это гонка двух вкладок с одним токеном:
       запрос обслуживается, цепочка живёт, окно от повтора не сдвигается;
    6. пользователь не в статусе `ACTIVE` (или удалён физически) — цепочка гасится;
    7. пароль пользователя задан не им и ещё не сменён (Р-100) — цепочка гасится.
-   Отсутствующее поле `refreshToken` — `400 Refresh token is required`, не `401`.
-   Успешный `refresh` обновляет `last_activity_at` не чаще раза в сутки (Р-101).

### 4.1.2. Выход из системы
-   **Метод**: `POST /api/v1/auth/logout` — публичный, `Authorization` не нужен.
-   **Тело запроса**: `{ "refreshToken": "..." }` (можно и без тела).
-   **Ответ: `204 No Content`** — и для живого токена, и для неизвестного, и для пустого тела.
    Иначе эндпоинт стал бы оракулом «существует ли такой токен». Битый JSON — `400`, тело не в JSON — `415`
    (общие отказы, §4).
-   Гасится **вся цепочка** по `family_id`, а не один токен: выход закрывает сессию целиком,
    включая токен, только что выданный параллельной вкладкой. Другие сессии того же
    пользователя (другие логины) не затрагиваются.
-   Журнал: `AUTH` / `LOGOUT` / `SUCCESS` с логином в `entityId` — только когда токен нашёлся и что-то
    было отозвано; 204 на неизвестный или уже погашенный токен записи не оставляет.
-   **Access-токен при выходе не отзывается** и живёт до своего `exp` — до 15 минут: все сервисы проверяют
    его без базы, чёрного списка нет (`../../AGENTS.md` §5 п. 4). То же после блокировки и
    удаления пользователя: доступ пропадает на первом `/refresh`, который будет отклонён.

### 4.1.3. Смена пароля при входе (Р-100)
-   **Метод**: `POST /api/v1/auth/change-password` — публичный, как `/login`; `Authorization` не нужен.
-   **Тело запроса**: `{ "username": "…", "currentPassword": "…", "newPassword": "…" }`.
-   **Проверка текущего пароля — та же, что у входа** (§4.1): лимит адреса, локаут, статус, те же тексты
    отказов и записи в журнал; неверный текущий пароль — `400 Invalid username or password` и неудачная
    попытка в счётчиках.
-   **Новый пароль**: политика — не короче 12 символов, заглавная, строчная, цифра и спецсимвол (PCI DSS v4.0),
    иначе `400 Password must be at least 12 characters long and include uppercase, lowercase, digit, and special
    character (PCI-DSS v4.0 compliant)`; не повторяет ни один из четырёх последних — текущий и три из
    `password_history` (PCI DSS 8.3.7, Р-102), иначе `400 The new password must differ from the last 4 passwords`.
    Прежний пароль уходит в `password_history`.
-   Валидация тела: `Username is required`, `Username must be a valid email address`, `Current password is
    required`, `New password is required` — `400`.
-   **Ответ `200`** — как у входа (§4.1): пара токенов или, со вторым фактором, шаг входа (`mfaRequired: true`);
    `passwordChangeRequired: false`. Флаг обязательной смены снимается, прочие сессии и начатые входы пользователя
    гасятся. Журнал: `USER` / `PASSWORD_CHANGE` `Password changed by its owner at sign-in` и `AUTH` / `LOGIN` /
    `SUCCESS` — без второго фактора сразу, с ним после кода.
-   Работает и без обязательной смены — как смена своего пароля по текущему.
-   `/refresh` пользователя с обязательной сменой отказывает (`401`) и гасит цепочку (§4.1.1).

### 4.1.4. Отзыв при блокировке, удалении и смене пароля
Все refresh-токены пользователя во всех его сессиях (`RefreshTokenService.revokeAllForUser`) гасят:
`PATCH /api/v1/users/{id}` со `status: BLOCKED`, сброс чужого пароля через `PATCH`, `DELETE /api/v1/users/{id}`,
смена пароля при входе (§4.1.3; кроме новой сессии), сброс второго фактора (§4.2) и автоблокировка (§4.1.6).
Блокировка, смена пароля и сброс фактора гасят и начатые входы — шаги второго фактора. С этого момента `/refresh`
для него отвечает 401; фактически доступ он теряет, когда истечёт его текущий access-токен (§4.1.2).

### 4.1.4a. Гонка «refresh против отзыва»
Refresh и отзыв одной цепочки могут идти одновременно (logout из другой вкладки, блокировка
администратором посреди refresh). Чтобы тот, кто коммитится вторым, видел работу первого:
ротация — условный `UPDATE … WHERE revoked_at IS NULL` (0 строк → 401, преемник не выпускается,
отзыв не затирается), а отзыв цепочки/пользователя сначала берёт `SELECT … FOR UPDATE` и лишь потом
делает bulk UPDATE — так он дожидается идущего refresh и гасит и вставленного им преемника.
Покрыто `RefreshTokenConcurrencyTest`.

### 4.1.5. Уборка
`RefreshTokenCleanupScheduler` (cron `auth.refresh.cleanup-cron`, по умолчанию `0 30 3 * * *`)
удаляет строки с `expires_at` в прошлом — refresh-токены и шаги входа второго фактора. Это только гигиена:
просроченный токен и шаг и так отклоняются. Выключается `auth.refresh.cleanup-enabled=false` (в тестовом профиле выключен).

### 4.1.6. Блокировка неактивных учёток (PCI DSS 8.2.6, Р-101)
`InactiveAccountScheduler` (cron `auth.inactivity.cron`, по умолчанию `0 45 3 * * *`) раз в сутки
блокирует учётки в статусе `ACTIVE`, у которых `last_activity_at` старше `auth.inactivity.max-idle`
(90 дней): статус `BLOCKED`, все refresh-токены гасятся, в журнале `USER` / `BLOCK` от `system`
(`Account … blocked: no activity for more than 90 days (PCI DSS 8.2.6), last activity …`).
Активность — вход, `refresh` (не чаще раза в сутки), создание учётки, разблокировка; это не «последний вход»,
и на экранах так не показывается. Администраторы не исключение: единственного заблокированного
администратора возвращают в базе (`../guides/deployment_guide.md` §20.3). Вернуть учётку — `PATCH /users/{id}`
со `status: ACTIVE`: разблокировка сбрасывает отсчёт. Выключается `auth.inactivity.enabled=false` (в тестовом
профиле выключен).

### 4.1.7. Второй фактор (PCI DSS 8.4.2, 8.5.1, Р-141)
TOTP по RFC 6238 — 6 цифр, шаг 30 секунд, HMAC-SHA1: Google Authenticator, Microsoft Authenticator и совместимые.
Оба эндпоинта публичны, как `/login`; шаг входа (`mfaToken`) выдают `/login` и `/change-password` после верного
пароля. Шаг живёт `auth.mfa.challenge-ttl` (5 минут), в базе — только его SHA-256, принятый код его гасит. С
выключенным фактором оба отвечают `400 The second factor is not enabled`.

1.  **Подключение** (`POST /api/v1/auth/mfa/setup`, тело `{ "mfaToken": "…" }`) — когда `mfaSetupRequired: true`.
    -   *Ответ `200`*: `{ "secret": "<32 символа base32>", "otpauthUri": "otpauth://totp/MilliKart%20Merchant%20Portal:<логин>?secret=…&issuer=…&algorithm=SHA1&digits=6&period=30" }`.
        Секрет — 160 случайных бит; хранится зашифрованным (AES-256-GCM, `MFA_ENCRYPTION_KEY`) и наружу больше не
        выходит. Подключение не завершено, пока не принят первый код; повторный вызов до этого выдаёт новый секрет.
    -   *Отказы*: `401 Sign-in step is invalid or expired. Sign in again.` — шаг неизвестен, истёк или израсходован,
        либо пользователь уже не `ACTIVE` или должен сменить пароль; `409 The second factor is already set up` —
        подключённый фактор заново не выдаётся, нужен сброс (§4.2): знающий пароль не подменит телефон владельца.
2.  **Код** (`POST /api/v1/auth/mfa/verify`, тело `{ "mfaToken": "…", "code": "123456" }`). `code` — 6 цифр из
    приложения или резервный код `XXXX-XXXX` (Р-142); сервер различает их по виду, у резервного регистр, дефис и
    пробел не важны.
    -   *Проверка кода из приложения*: код текущего шага времени или соседнего (±30 секунд расхождения часов). Код
        шага не позже последнего принятого не проходит — один код дважды не входит (8.5.1).
    -   *Проверка резервного кода*: равен ли он одному из неизрасходованных (BCrypt, до десяти сравнений); принятый
        гаснет. Подключение резервным кодом не завершить — до подключения кодов нет.
    -   Лимит адреса и локаут — общие с паролем (§4.1): неверный код любого вида — неудача в обоих счётчиках, шесть
        неудач подряд, вместе с паролями, — локаут.
    -   *Ответ `200`* — пара токенов, как у входа (§4.1). Шаг гаснет, неудачи пользователя и его доля в лимите
        адреса снимаются. Первый принятый код подтверждает подключение — `USER` / `MFA_ENROLL` — и ответ несёт
        `backupCodes`: 10 резервных кодов, единственный раз, когда они видны. После входа резервным кодом ответ несёт
        `backupCodesLeft` — сколько осталось. Журнал входа — `AUTH` / `LOGIN` / `SUCCESS` `Login successful, role …,
        second factor verified` или `…, second factor verified with a backup code, N left`.
    -   *Отказы* — в порядке проверки:

        | Код | `message` | Когда | Журнал |
        |:---|:---|:---|:---|
        | `400` | `Sign-in step token is required`, `Code is required`, `Code must be 6 digits or a backup code` | не прошла валидация тела; неудачей не считается | — |
        | `401` | `Sign-in step is invalid or expired. Sign in again.` | шаг неизвестен, истёк или израсходован; пароль сбросили после шага | — |
        | `429` | `Too many login attempts. Please try again later.` | лимит адреса или идущая попытка в тот же логин, как у входа | как у входа |
        | `400` | `Account is not active. Please contact your administrator.` | статус не `ACTIVE` | `AUTH` / `LOGIN` / `DENIED` |
        | `400` | `Account is locked due to multiple failed login attempts. Please try again in N minutes.` | учётка в локауте | `AUTH` / `LOGIN` / `DENIED` |
        | `400` | `Set up the second factor first` | секрета нет — не вызван `/mfa/setup` | — |
        | `400` | `Invalid code` | код неверный, вне окна или уже принятый; резервный — неверный или израсходованный; считается неудачей | `AUTH` / `LOGIN` / `DENIED` `Login refused: wrong second-factor code` или `… wrong backup code` |
3.  **Резервные коды вошедшего** (Р-142) — с access-токеном, только свои; под `/users`, потому что `/auth` публичен.
    -   `GET /api/v1/users/me/mfa-backup-codes` → `{ "mfaEnabled": true, "remaining": 7 }`; без подключённого
        фактора — `mfaEnabled: false`, `remaining: 0`.
    -   `POST /api/v1/users/me/mfa-backup-codes`, тело `{ "code": "123456" }` — свежий код **из приложения**, не
        резервный: новые коды получает владелец телефона, а не завладевший сессией. Ответ `200`: `{ "codes": [10 кодов] }`;
        прежние гаснут целиком, журнал — `USER` / `MFA_BACKUP_CODES` `New backup codes issued to their owner; the
        previous ones are void`.
    -   *Отказы `POST`*: `400 Code is required`, `Code must be 6 digits` — валидация; `403 Access denied` — учётка не
        `ACTIVE`; `400 The second factor is not set up`; `400 Account is locked …`; `429` — лимит адреса;
        `400 Invalid code` — неудача входа в общем счётчике, `USER` / `MFA_BACKUP_CODES` / `DENIED`
        `New backup codes refused: wrong second-factor code`; `400 The second factor is not enabled` — фактор выключен.

### 4.1.8. Восстановление пароля по почте (Р-144)
Ссылка из письма и код второго фактора: письмо доказывает владение почтой, код — телефоном. Ссылка только меняет
пароль, сессии не выдаёт — дальше обычный вход (§4.1, §4.1.7). Все три эндпоинта публичны, как `/login`.
Выключено (`AUTH_PASSWORD_RESET_ENABLED=false`, по умолчанию) или выключен второй фактор — `request` и `confirm`
отвечают `404`.

Письмо получает только учётка `ACTIVE` с подключённым вторым фактором и не `SYSTEM_ADMIN`: пароль администратора
сбрасывает другой администратор (§4.2), единственному — администратор сервера в базе
(`../guides/deployment_guide.md` §20.3a); без фактора — администратор или руководитель, как раньше.

1.  **Настройки для формы** (`GET /api/v1/auth/password-reset/config`) → `200`
    `{ "enabled": true, "linkTtlMinutes": 30, "resendAfterMinutes": 5 }`. Отвечает и выключенное — `enabled: false`;
    по нему форма входа показывает ссылку «Забыли пароль?», сроки на экране — отсюда.
2.  **Запрос ссылки** (`POST /api/v1/auth/password-reset/request`, тело `{ "username": "user@company.az" }`) →
    **всегда `202` без тела**: есть логин или нет, подходит учётка или нет, исчерпан лимит или нет. Письмо уходит
    после коммита в отдельном потоке — время ответа SMTP не ждёт.
    -   Лимит адреса: `auth.password-reset.address-limit` (10) запросов за `address-window` (15 минут); сверх — запрос
        молча не обрабатывается, журнал — `AUTH` / `RATE_LIMIT` / `DENIED` один раз за окно.
    -   Одно письмо на логин за `resend-after` (5 минут), занимается и несуществующий логин.
    -   Подходящей учётке — новая ссылка (прежние гаснут): 32 случайных байта, в базе SHA-256, живёт `link-ttl`
        (30 минут), одноразовая. Адрес — `PORTAL_BASE_URL` + `/reset-password#token=…`: токен во фрагменте не уходит
        серверу и не попадает в логи nginx и `Referer`. Журнал — `AUTH` / `PASSWORD_RESET_REQUEST` / `SUCCESS`.
    -   Неподходящей — ни письма, ни ссылки; журнал — `AUTH` / `PASSWORD_RESET_REQUEST` / `DENIED`
        `Reset link not sent: <причина>` (`no such account`, `account status …`, `unrecognised role`,
        `system administrators are reset only by another administrator`, `second factor not set up`).
    -   Почтовый сервер не принял письмо — ссылка гасится; ERROR `MAIL_SEND_FAILED` и запись `AUTH` /
        `PASSWORD_RESET_REQUEST` / `UNRESOLVED` — не чаще раза в 5 минут на экземпляр, остальные — WARN.
    -   *Отказ*: `400` — не прошла валидация тела (`Username is required`, `Username must be a valid email address`).
3.  **Смена пароля** (`POST /api/v1/auth/password-reset/confirm`, тело
    `{ "token": "…", "newPassword": "…", "code": "123456" }`) → `204`. `code` — как в §4.1.7: 6 цифр из приложения
    или резервный код. Пароль — по политике §4.1.3, не из четырёх последних. После смены: ссылки пользователя
    гаснут, все refresh-токены отзываются, начатые шаги входа удаляются, неудачи снимаются,
    `passwordChangeRequired` сбрасывается; журнал — `USER` / `PASSWORD_RESET` / `SUCCESS`; владельцу уходит
    письмо «пароль изменён» без ссылки.
    -   Код проверяется **до** истории паролей: держатель одной ссылки не узнаёт, был ли пароль среди прежних.
        Принятый код из приложения второй раз не принимается, даже если пароль отвергнут.
    -   *Отказы* — в порядке проверки:

        | Код | `message` | Когда | Журнал |
        |:---|:---|:---|:---|
        | `400` | `Reset link token is required`, `New password is required`, `Code must be 6 digits or a backup code`, правила пароля | не прошла валидация тела | — |
        | `400` | `The password reset link is invalid or expired. Request a new one.` | ссылка неизвестна, истекла или израсходована; учётка перестала подходить (статус, роль, фактор) | при неподходящей учётке — `AUTH` / `PASSWORD_RESET` / `DENIED` |
        | `429` | `Too many login attempts. Please try again later.` | лимит адреса или идущая попытка в тот же логин, как у входа | как у входа |
        | `400` | `Account is locked due to multiple failed login attempts. Please try again in N minutes.` | учётка в локауте | `AUTH` / `PASSWORD_RESET` / `DENIED` |
        | `400` | `Invalid code` | код неверный; считается неудачей входа (§4.1), ссылка остаётся | `AUTH` / `PASSWORD_RESET` / `DENIED` `Password reset refused: wrong second-factor code` или `… wrong backup code` |
        | `400` | `The new password must differ from the last 4 passwords` | пароль из истории; ссылка остаётся | — |

### 4.2. Управление Пользователями (CRUD)
Доступно ролям `SYSTEM_ADMIN` и `COMPANY_HEAD`. **Руководитель выдаёт и правит только роли ниже своей** —
`COMPANY_MANAGER`, `COMPANY_EMPLOYEE` — в своей компании, и себя (Р-85). Создание, правка и удаление сверяют
статус актора с базой: актор, чья учётка уже не `ACTIVE`, получает `403 Access denied` и запись `DENIED`
`Denied: actor account is <статус>` — заблокированный за время жизни токена не снимет блокировку сам.

1.  **Создать пользователя** (`POST /api/v1/users`)
    -   *Тело*:
        ```json
        { "username": "manager@comp01.com", "password": "<12+ символов: заглавная, строчная, цифра, спецсимвол>",
          "fullName": "…", "role": "COMPANY_EMPLOYEE", "companyId": "comp-01", "terminalIds": [1001, 1002],
          "dmsLinksAllowed": false }
        ```
        **`dmsLinksAllowed`** (Р-132) — может ли создавать DMS-ссылки; не передан — `true`. Запретить можно только
        ролям компании, у `SYSTEM_ADMIN` и `AUDITOR` право всегда `true`.
        **`terminalIds`** (Р-131) — терминалы, которые видит сотрудник: `COMPANY_EMPLOYEE` обязателен хотя бы
        один, и все — его компании (заблокированные тоже); остальным ролям список не передаётся — руководитель и
        менеджер видят все терминалы компании, администратор и аудитор — все компании. Повторы схлопываются.
        Логин обрезается и приводится к нижнему регистру. `companyId` обязателен для ролей компании
        (`COMPANY_HEAD`, `COMPANY_MANAGER`, `COMPANY_EMPLOYEE`); у `SYSTEM_ADMIN` и `AUDITOR` его можно не
        передавать, пустая строка — то же, что без компании. Роль по словарю не проверяется: учётке с неизвестной ролью везде отказывают (`../../AGENTS.md` §6).
    -   *Кто*: *админ* — любого пользователя в любую компанию; *руководитель* — только в свою компанию и только
        с ролями `COMPANY_MANAGER`, `COMPANY_EMPLOYEE`.
    -   *Ответ `201`*: `UserResponse` (как в списке ниже), `passwordChangeRequired: true` — пароль задал не
        владелец, он сменит его при первом входе (Р-100).
    -   *Отказы* — в порядке проверки:

        | Код | `message` | Когда | Журнал |
        |:---|:---|:---|:---|
        | `400` | `Username is required`, `Username must be a valid email address`, `Username must be at most 255 characters`, `Password is required`, `Full name is required`, `Full name must be at most 255 characters`, `Role is required`, текст политики пароля (§4.1.3) | не прошла валидация тела | — |
        | `403` | `Access denied` | учётка актора не `ACTIVE` | `USER` / `CREATE` / `DENIED` |
        | `403` | `Cannot create user for another company` | руководитель не указал `companyId` или указал чужую | — |
        | `403` | `Cannot assign this role` | руководитель выдаёт роль не из `COMPANY_MANAGER`, `COMPANY_EMPLOYEE` | `USER` / `CREATE` / `DENIED` |
        | `403` | `Access denied` | прочие роли | — |
        | `400` | `Username already exists` | логин занят, в том числе удалённой учёткой | — |
        | `400` | `Role <ROLE> requires a company` | роль компании без `companyId` (Р-103) | — |
        | `400` | `Company not found` | компании нет или она удалена | — |
        | `400` | `An employee needs at least one terminal` | сотрудник без `terminalIds` или с пустым списком | — |
        | `400` | `Terminals [<id>, …] do not belong to company <id>` | терминала нет или он чужой компании | — |
        | `400` | `Terminals are assigned to employees only` | `terminalIds` у роли не `COMPANY_EMPLOYEE` | — |
        | `400` | `At most 500 terminals can be assigned`, `Terminal ID must not be null` | не прошла валидация списка | — |
        | `400` | `DMS links can be forbidden to company roles only` | `dmsLinksAllowed: false` у `SYSTEM_ADMIN` или `AUDITOR` (Р-132) | — |
        | `409` | `The request conflicts with existing data` | одновременный запрос успел занять тот же ключ между проверкой и записью; повтор получит отказ выше | — |

    -   *Журнал*: `USER` / `CREATE` `Created user <логин> with role <роль> in company <id>[ with terminals [<id>, …]][, DMS links forbidden]`.
2.  **Список пользователей** (`GET /api/v1/users`) — постранично (P2-1).
    -   *Админ* видит всех; *руководитель* — только пользователей своей компании, руководитель без компании —
        пустую страницу. Остальные роли — `403 Access denied`, без записи в журнал.
    -   *Параметры*: `page` (по умолчанию `0`), `size` (по умолчанию `20`, потолок `200`). Значения **приводятся**,
        а не отклоняются: `?page=-1&size=0` отвечает `200`. Нечисловое значение — `400` (§4).
    -   *Поиск и фильтр* (P3-1): `search` — подстрока без учёта регистра по
        `username`, `fullName`, `companyId` и **названию компании**; `%` и `_` ищутся буквально
        (экранируются, ввод `%` не возвращает всю таблицу). Пустая или пробельная строка — то же,
        что отсутствие параметра; длиннее 100 символов — обрезается. `role` — точное значение
        роли (регистр не важен); неизвестная роль трактуется как отсутствие фильтра, не `400`.
        Оба фильтра работают **внутри** ролевого скоупа: `COMPANY_HEAD` поиском чужую компанию
        не достаёт. `totalElements` считает отфильтрованное.
    -   *Порядок*: по `username`, при совпадении — по `id`. Довесок обязателен: сортировка по
        неуникальному ключу позволяет базе расположить одинаковые записи по-разному в ответе
        на соседние запросы, и запись попадает на обе страницы сразу или ни на одну.
    -   *Ответ* — `PagedResponse`:
        ```json
        {
          "content": [
            {
              "id": "…", "username": "head@comp01.com", "fullName": "…",
              "role": "COMPANY_HEAD", "companyId": "comp-01",
              "status": "ACTIVE", "createdAt": "…", "passwordChangeRequired": false, "dmsLinksAllowed": true,
              "mfaEnabled": true, "terminalIds": []
            }
          ],
          "totalElements": 1, "totalPages": 1, "size": 20, "number": 0
        }
        ```
        Мягко удалённые учётные записи (`status = DELETED`) не входят ни в `content`, ни
        в `totalElements` — фильтр выполняется в запросе, а не после чтения страницы. `terminalIds` — терминалы
        сотрудника по возрастанию номера, у остальных ролей пусто; для страницы — одним запросом. `mfaEnabled` —
        второй фактор подключён, то есть подтверждён первым кодом (Р-141).
3.  **Получить пользователя** (`GET /api/v1/users/{id}`) — `UserResponse`.
    -   *Кто*: *админ* — любого; *руководитель* — пользователя своей компании.
    -   *Отказы*: `400 User not found` — нет такого или он удалён (`DELETED`); `403 Access denied` — чужая
        компания и прочие роли, без записи в журнал.
4.  **Редактировать пользователя** (`PATCH /api/v1/users/{id}`)
    -   *Тело* — все поля необязательны, `null` или отсутствие поля значит «не менять»; пустой или из одних
        пробелов `password` — тоже «не менять», политикой паролей он не проверяется:
        ```json
        { "fullName": "…", "role": "COMPANY_MANAGER", "password": "…", "status": "BLOCKED", "companyId": "comp-02",
          "terminalIds": [1001], "dmsLinksAllowed": false }
        ```
    -   *Кто кого*: *админ* — любого; *руководитель* — пользователей своей компании с ролями
        `COMPANY_MANAGER`, `COMPANY_EMPLOYEE` и себя; выдаёт только эти две роли (Р-85). Роль, совпадающая с
        текущей, — не выдача.
    -   *`status`* — только `ACTIVE` или `BLOCKED`, сравнение точное (Р-103). `DELETED` ставит только `DELETE`.
        `BLOCKED` гасит refresh-токены сразу (§4.1.4); `ACTIVE` у заблокированного сбрасывает отсчёт неактивности
        (§4.1.6).
    -   *`companyId`* (Р-90): перевести пользователя в другую компанию может только
        *админ*; компания должна существовать. Пустая строка снимает компанию. Совпадающее с текущим
        значение — не перевод и доступно всем, кому доступна правка.
    -   *`terminalIds`* (Р-131) — заменяет список целиком. Итог проверяется по правилам создания, но только когда
        запрос меняет терминалы, роль или компанию: сотрудника, заведённого до назначений, можно переименовать и
        заблокировать, не раздавая ему терминалы. Стать сотрудником — только с терминалами в том же запросе;
        перевод сотрудника в другую компанию — только с её терминалами (прежние ей не принадлежат). Ставший
        не сотрудником назначения теряет. Отказ откатывает весь запрос.
    -   *`dmsLinksAllowed`* (Р-132) — право создавать DMS-ссылки. Меняет *админ* — любому, *руководитель* — тем, кого
        правит, но не себе, как роль и статус. Запретить можно только ролям компании; ставший `SYSTEM_ADMIN` или
        `AUDITOR` право получает обратно. Действует со следующего токена пользователя, как новая роль (до 15 минут).
    -   *Роль компании без компании запрещена*: если запрос меняет роль или компанию и в итоге у
        `COMPANY_HEAD`, `COMPANY_MANAGER` или `COMPANY_EMPLOYEE` нет `companyId` —
        `400 Role … requires a company`, и откатывается весь запрос. Запросы, которые роль и компанию
        не трогают (блокировка, переименование), старую запись без компании не отклоняют.
    -   *Пароль* (Р-100, Р-102): переданный `password` проходит политику паролей (§4.1.3). Чужой пароль,
        заданный через `PATCH`, пользователь сменит при следующем входе (`passwordChangeRequired: true` в
        ответе); свой пароль владелец задаёт сам — смены он не требует. При любой смене пароля, своего или
        чужого, все refresh-токены пользователя гасятся сразу, как у `/auth/change-password`: у владельца
        заканчивается и текущая сессия, и экран после сохранения выходит. Свой пароль
        не повторяет ни один из четырёх последних; чужой с историей не сверяется — отказ сказал бы
        администратору, какие пароли пользователь недавно использовал. Прежний пароль в обоих случаях уходит
        в `password_history`.
    -   *Сессии*: новая роль, компания и право на DMS-ссылки вступают в силу при следующем `/refresh` — он выпускает токен по текущей
        строке пользователя; до того живёт выданный access-токен (до 15 минут).
    -   *Ответ `200`*: `UserResponse`.
    -   *Отказы* — в порядке проверки:

        | Код | `message` | Когда | Журнал |
        |:---|:---|:---|:---|
        | `400` | текст политики пароля (§4.1.3), `Full name must be at most 255 characters` | не прошла валидация тела | — |
        | `400` | `User not found` | нет такого пользователя или он удалён | — |
        | `403` | `Access denied` | учётка актора не `ACTIVE` | `USER` / `UPDATE` / `DENIED` |
        | `403` | `Access denied` | чужая компания или роль без права правки | — |
        | `403` | `Access denied` | руководитель правит не себя и не `COMPANY_MANAGER`/`COMPANY_EMPLOYEE` | `USER` / `UPDATE` / `DENIED` |
        | `400` | `User status must be ACTIVE or BLOCKED` | иной `status` | — |
        | `400` | `The new password must differ from the last 4 passwords` | свой пароль повторяет один из четырёх последних | — |
        | `403` | `Cannot assign this role` | руководитель выдаёт роль не из `COMPANY_MANAGER`, `COMPANY_EMPLOYEE` | `USER` / `UPDATE` / `DENIED` |
        | `403` | `Cannot move a user to another company` | не админ меняет `companyId` | `USER` / `UPDATE` / `DENIED` |
        | `400` | `Company not found` | админ переводит в несуществующую или удалённую компанию | — |
        | `400` | `Role <ROLE> requires a company` | итог — роль компании без компании | — |
        | `400` | `An employee needs at least one terminal`, `Terminals [<id>, …] do not belong to company <id>`, `Terminals are assigned to employees only` | итог по терминалам (Р-131) | — |
        | `403` | `Cannot change your own DMS link permission` | руководитель меняет право на DMS-ссылки себе (Р-132) | `USER` / `UPDATE` / `DENIED` |
        | `400` | `DMS links can be forbidden to company roles only` | `dmsLinksAllowed: false`, а итоговая роль — `SYSTEM_ADMIN` или `AUDITOR` | — |

    -   *Журнал*: одна запись `UPDATE` с перечнем изменений (`role A -> B`, `companyId A -> B`, `status …`,
        `terminals [1001, 1002] -> [1002]`, `dmsLinksAllowed true -> false`, `fullName`, `password` — фактом); смена пароля и статуса — ещё и свои `PASSWORD_CHANGE`,
        `BLOCK`/`UNBLOCK`.
5.  **Удалить пользователя** (`DELETE /api/v1/users/{id}`) — мягкое удаление: `status = DELETED`.
    -   *Кто*: как у правки — *админ* любого, *руководитель* себя и `COMPANY_MANAGER`/`COMPANY_EMPLOYEE` своей
        компании.
    -   *Ответ `204`*. Все refresh-токены пользователя гасятся (§4.1.4), назначенные терминалы снимаются (Р-131):
        живой access-токен удалённого сотрудника больше ничего не показывает. Повторный `DELETE` удалённого проходит и
        пишет запись ещё раз.
    -   *Отказы*: `400 User not found` — нет такого пользователя; `403 Access denied` — на тех же основаниях, что
        у правки (неактивный актор и руководитель на чужой роли — с записью `USER` / `DELETE` / `DENIED`).
    -   *Журнал*: `USER` / `DELETE` `Soft deleted user <логин> (role <роль>)`.
6.  **Сбросить второй фактор** (`POST /api/v1/users/{id}/mfa-reset`, без тела, Р-141) — потерянный телефон.
    -   *Кто*: как у правки — *админ* любого, *руководитель* `COMPANY_MANAGER`/`COMPANY_EMPLOYEE` своей компании.
        **Себе — никто**: иначе знающий пароль и захвативший сессию снял бы фактор с себя.
    -   *Ответ `200`*: `UserResponse` с `mfaEnabled: false`. Секрет и резервные коды стираются, все refresh-токены и
        начатые входы пользователя гасятся (§4.1.4); при следующем входе фактор подключают заново (§4.1.7). Неподключённый фактор
        сбрасывается так же.
    -   *Отказы*: `400 User not found` — нет такого или он удалён; `403 Access denied` — на тех же основаниях, что у
        правки (с записью `USER` / `MFA_RESET` / `DENIED` у неактивного актора и руководителя на чужой роли);
        `403 Cannot reset your own second factor` — `USER` / `MFA_RESET` / `DENIED`.
    -   *Журнал*: `USER` / `MFA_RESET` `Second factor reset for <логин>[ (it was not set up)]; it is set up again at the next sign-in`.

---

## 5. Коллекция Postman
- **[Auth.postman_collection.json](../../auth/Auth.postman_collection.json)** — все эндпоинты сервиса.
  Запросы `Login`, `Change Password`, `MFA Verify` и `Refresh` сохраняют access-токен в переменную коллекции
  `authToken` и refresh-токен в `refreshToken`, только если ответ их содержит; `Login` и `Change Password` со
  вторым фактором сохраняют шаг входа в `mfaToken`, его берут `MFA Setup` и `MFA Verify` (код — из приложения или
  резервный); `Backup Codes Status` и `New Backup Codes` — с `authToken`; `Password Reset Config`, `Password Reset Request` и
  `Password Reset Confirm` — без токена, токен ссылки — из письма (после `#token=`); `Refresh` и `Logout` берут `{{refreshToken}}`
  оттуда. `Create User` сохраняет id созданного пользователя в `userId`. Токен из `Login` подставляют и в
  переменную `authToken` коллекции `directory`.

## 6. Конфигурация
Переменные `auth` (срок токенов, окно ротации, уборка, неактивность, лимит входа, второй фактор и его ключ,
восстановление пароля и почта, bootstrap, доверенные прокси) —
таблица в `../guides/deployment_guide.md` §20.1.

> ⚠ `AUTH_REFRESH_TTL` (`auth.refresh.ttl`, по умолчанию `PT20M`) не ставить меньше 20 минут: фронтенд
> обновляет пару раз в 5 минут и выходит сам после 15 минут простоя, и более короткий срок обрывал бы живую сессию.
