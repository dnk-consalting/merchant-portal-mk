/**
 * Токены живут только здесь. Access — в памяти: в localStorage его прочитает XSS, в состояние React тоже не
 * класть. Refresh — в localStorage, чтобы пережить перезагрузку.
 */
import { parseRole, type Role } from '../types/role';

export interface UserProfile {
  /** Логин из токена; не прочитался — из формы входа или пусто. */
  email: string;
  role: Role;
  /** У SYSTEM_ADMIN и системного AUDITOR компании нет. */
  companyId?: string;
  /** Может ли создавать DMS-ссылки: только явное true. Решает сервер. */
  dmsLinksAllowed: boolean;
}

/** Ответ /login и /refresh. */
export interface LoginResponse {
  token: string;
  expiresIn: number;
  role: string;
  refreshToken: string;
  refreshExpiresIn: number;
  /** Секунд до конца сессии; после него /refresh отвечает 401 и нужен новый вход. */
  sessionExpiresIn: number;
  /** Пароль задал не владелец: токенов нет, сначала /change-password. */
  passwordChangeRequired?: boolean;
  /** Пароль верен, но токенов нет, пока не введён код второго фактора. */
  mfaRequired?: boolean;
  /** Второй фактор ещё не подключён: сначала `/mfa/setup`. */
  mfaSetupRequired?: boolean;
  mfaToken?: string | null;
  /** Приходят только в ответе, подтвердившем подключение второго фактора. */
  backupCodes?: string[] | null;
  /** Остаток кодов, только после входа резервным кодом. */
  backupCodesLeft?: number | null;
}

export type AuthErrorCode =
  | 'UNKNOWN_ROLE'
  | 'MALFORMED_RESPONSE'
  | 'NO_REFRESH_TOKEN'
  | 'SESSION_CLEARED'
  | 'PASSWORD_CHANGE_REQUIRED';

export class AuthError extends Error {
  readonly code: AuthErrorCode;

  constructor(code: AuthErrorCode, message: string) {
    super(message);
    this.name = 'AuthError';
    this.code = code;
  }
}

export const REFRESH_TOKEN_KEY = 'mp_refresh_token';

/**
 * Выход по простою (PCI DSS 8.2.8), отметка общая для вкладок. Refresh-токен без обновления живёт 20 минут,
 * поэтому обновляем его чаще.
 */
export const LAST_ACTIVITY_KEY = 'mp_last_activity';
export const IDLE_TIMEOUT_MS = 15 * 60 * 1000;
export const KEEP_ALIVE_AFTER_MS = 5 * 60 * 1000;

// Токен и профиль, оставшиеся от старых сборок: стираем при загрузке.
const LEGACY_KEYS = ['token', 'user'] as const;

let accessToken: string | null = null;
let currentUser: UserProfile | null = null;
let lastTokenAt = 0;
// Копия в памяти: если хранилище недоступно, вкладка считает простой сама.
let lastActivityInMemory = 0;
// Сессию закрыл простой: форма входа скажет об этом один раз.
let endedByIdle = false;
// Если /refresh ответил 401 после этого момента, сессия дошла до предельного срока.
let sessionEndsAt = 0;
let endedBySessionLimit = false;
// Растёт при каждом сбросе, чтобы поздний ответ /refresh не вернул сессию после выхода.
let sessionGeneration = 0;
const listeners = new Set<() => void>();

const notify = () => {
  listeners.forEach((listener) => listener());
};

export const getAccessToken = (): string | null => accessToken;

export const getSessionGeneration = (): number => sessionGeneration;

// localStorage бывает запрещён, поэтому всё под try/catch.
export const getRefreshToken = (): string | null => {
  try {
    const value = localStorage.getItem(REFRESH_TOKEN_KEY);
    return value && value.length > 0 ? value : null;
  } catch (error) {
    console.warn('[auth] localStorage is not readable; treating as no session', error);
    return null;
  }
};

const writeRefreshToken = (value: string | null) => {
  try {
    if (value === null) {
      localStorage.removeItem(REFRESH_TOKEN_KEY);
    } else {
      localStorage.setItem(REFRESH_TOKEN_KEY, value);
    }
  } catch (error) {
    console.warn('[auth] localStorage is not writable; session will not survive a reload', error);
  }
};

export const getLastActivity = (): number => {
  let stored = 0;
  try {
    const value = Number(localStorage.getItem(LAST_ACTIVITY_KEY));
    stored = Number.isFinite(value) ? value : 0;
  } catch {
    // Хранилище недоступно — считаем по памяти вкладки.
  }
  return Math.max(stored, lastActivityInMemory);
};

export const markActivity = (now: number): void => {
  lastActivityInMemory = now;
  try {
    localStorage.setItem(LAST_ACTIVITY_KEY, String(now));
  } catch {
    // Другие вкладки не узнают о действии и посчитают простой сами.
  }
};

/** Нет отметки — считаем, что время простоя вышло. */
export const isIdleExpired = (now: number): boolean => now - getLastActivity() > IDLE_TIMEOUT_MS;

export const getLastTokenAt = (): number => lastTokenAt;

export const markEndedByIdle = (): void => {
  endedByIdle = true;
};

/** Чтение и сброс раздельно: StrictMode вызывает инициализатор дважды, и сообщение потерялось бы. */
export const hasIdleNotice = (): boolean => endedByIdle;

export const clearIdleNotice = (): void => {
  endedByIdle = false;
};

/** Срок неизвестен — считаем, что он не вышел. */
export const isSessionLimitReached = (now: number): boolean => sessionEndsAt > 0 && now >= sessionEndsAt;

export const markEndedBySessionLimit = (): void => {
  endedBySessionLimit = true;
};

export const hasSessionLimitNotice = (): boolean => endedBySessionLimit;

export const clearSessionLimitNotice = (): void => {
  endedBySessionLimit = false;
};

export const getUser = (): UserProfile | null => currentUser;

export const subscribe = (listener: () => void): (() => void) => {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
};

export const clearSession = (): void => {
  const hadSession = accessToken !== null || currentUser !== null || getRefreshToken() !== null;
  sessionGeneration += 1;
  accessToken = null;
  currentUser = null;
  sessionEndsAt = 0;
  writeRefreshToken(null);
  if (hadSession) {
    notify();
  }
};

// Чистим только память: хранилище уже очистила другая вкладка.
const dropInMemorySession = (): void => {
  sessionGeneration += 1;
  const had = accessToken !== null || currentUser !== null;
  accessToken = null;
  currentUser = null;
  sessionEndsAt = 0;
  if (had) {
    notify();
  }
};

/**
 * Нет токенов или роль незнакома — сбрасываем сессию и бросаем AuthError. Роль по умолчанию не подставлять:
 * пользователь получит чужие права.
 */
export const applyLoginResponse = (data: LoginResponse, emailHint?: string): UserProfile => {
  if (!data || typeof data.token !== 'string' || data.token.length === 0
      || typeof data.refreshToken !== 'string' || data.refreshToken.length === 0) {
    clearSession();
    throw new AuthError('MALFORMED_RESPONSE', 'Auth response has no tokens; login refused');
  }

  const role = parseRole(data.role);
  if (role === null) {
    clearSession();
    throw new AuthError(
      'UNKNOWN_ROLE',
      `Server returned an unrecognised role "${String(data.role)}"; login refused`,
    );
  }

  const claims = decodeJwtClaims(data.token);
  const email = typeof claims?.sub === 'string' && claims.sub.length > 0
    ? claims.sub
    : (emailHint ?? '');
  const companyId = claims?.companyId !== undefined && claims.companyId !== null
    ? String(claims.companyId)
    : undefined;

  accessToken = data.token;
  writeRefreshToken(data.refreshToken);
  lastTokenAt = Date.now();
  // Без этого поля срок неизвестен: сообщения о нём не будет, но сессию сервер всё равно закроет.
  sessionEndsAt = typeof data.sessionExpiresIn === 'number' && data.sessionExpiresIn > 0
    ? lastTokenAt + data.sessionExpiresIn * 1000
    : 0;
  currentUser = { email, role, companyId, dmsLinksAllowed: claims?.dmsLinks === true };
  notify();
  return currentUser;
};

// Подпись здесь не проверяется: права по этим данным не решать, только показывать и подсказывать.
const decodeJwtClaims = (token: string): Record<string, unknown> | null => {
  try {
    const payload = token.split('.')[1];
    if (!payload) {
      return null;
    }
    const base64 = payload.replace(/-/g, '+').replace(/_/g, '/');
    const padded = base64.padEnd(Math.ceil(base64.length / 4) * 4, '=');
    const bytes = Uint8Array.from(atob(padded), (c) => c.charCodeAt(0));
    const parsed: unknown = JSON.parse(new TextDecoder().decode(bytes));
    return parsed !== null && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : null;
  } catch {
    return null;
  }
};

if (typeof window !== 'undefined') {
  try {
    LEGACY_KEYS.forEach((key) => localStorage.removeItem(key));
  } catch {
    // Хранилище недоступно — нечего и чистить.
  }

  // Вышли в одной вкладке — выходим и в остальных: их access-токены ещё действуют.
  window.addEventListener('storage', (event) => {
    // key === null — хранилище очистили целиком, refresh-токена тоже нет.
    const refreshGone = event.key === null
      ? getRefreshToken() === null
      : (event.key === REFRESH_TOKEN_KEY && event.newValue === null);
    if (refreshGone) {
      // Другая вкладка вышла по простою или по сроку: форма входа скажет об этом и здесь.
      if (isIdleExpired(Date.now())) {
        endedByIdle = true;
      } else if (isSessionLimitReached(Date.now())) {
        endedBySessionLimit = true;
      }
      dropInMemorySession();
    }
  });
}
