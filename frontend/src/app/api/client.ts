import axios, { type AxiosResponse, type InternalAxiosRequestConfig } from 'axios';
import {
  AuthError,
  applyLoginResponse,
  clearSession,
  getAccessToken,
  getRefreshToken,
  getSessionGeneration,
  isSessionLimitReached,
  markEndedBySessionLimit,
  type LoginResponse,
  type UserProfile,
} from '../auth/session';

/** Сам AxiosError в лог не класть: в нём тело запроса, а там бывает refresh-токен. */
export const describeError = (error: unknown): string => {
  if (axios.isAxiosError(error)) {
    return error.response
      ? `HTTP ${error.response.status} ${error.config?.method?.toUpperCase() ?? ''} ${error.config?.url ?? ''}`
      : `network error: ${error.code ?? error.message}`;
  }
  return error instanceof Error ? `${error.name}: ${error.message}` : String(error);
};

// Пусто — запросы идут на тот же домен. Другой адрес API задаёт VITE_API_BASE_URL.
export const apiClient = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL ?? '',
  headers: {
    'Content-Type': 'application/json',
  },
});

const LOGIN_PATH = '/api/v1/auth/login';
const REFRESH_PATH = '/api/v1/auth/refresh';
const LOGOUT_PATH = '/api/v1/auth/logout';
const CHANGE_PASSWORD_PATH = '/api/v1/auth/change-password';
export const MFA_SETUP_PATH = '/api/v1/auth/mfa/setup';
export const MFA_VERIFY_PATH = '/api/v1/auth/mfa/verify';
export const PASSWORD_RESET_CONFIG_PATH = '/api/v1/auth/password-reset/config';
export const PASSWORD_RESET_REQUEST_PATH = '/api/v1/auth/password-reset/request';
export const PASSWORD_RESET_CONFIRM_PATH = '/api/v1/auth/password-reset/confirm';

// На эти пути токен не шлём и после 401 сессию не обновляем: иначе /refresh вызывал бы сам себя по кругу.
const AUTH_PATHS: ReadonlySet<string> = new Set([
  LOGIN_PATH, REFRESH_PATH, LOGOUT_PATH, CHANGE_PASSWORD_PATH, MFA_SETUP_PATH, MFA_VERIFY_PATH,
  PASSWORD_RESET_CONFIG_PATH, PASSWORD_RESET_REQUEST_PATH, PASSWORD_RESET_CONFIRM_PATH,
]);

const isAuthEndpoint = (url: string | undefined): boolean => {
  if (!url) {
    return false;
  }
  try {
    // url бывает относительным и абсолютным (с baseURL).
    return AUTH_PATHS.has(new URL(url, window.location.origin).pathname);
  } catch {
    return false;
  }
};

interface RetriableRequestConfig extends InternalAxiosRequestConfig {
  _retried?: boolean;
}

let refreshInFlight: Promise<UserProfile> | null = null;

/**
 * Обновление одно на все параллельные 401. Отказ сервера и незнакомая роль сбрасывают сессию, сетевая ошибка —
 * нет.
 */
export const refreshSession = (): Promise<UserProfile> => {
  if (refreshInFlight === null) {
    refreshInFlight = doRefresh().finally(() => {
      refreshInFlight = null;
    });
  }
  return refreshInFlight;
};

const doRefresh = async (): Promise<UserProfile> => {
  const refreshToken = getRefreshToken();
  if (refreshToken === null) {
    // Access-токен без refresh-токена не оставляем.
    clearSession();
    throw new AuthError('NO_REFRESH_TOKEN', 'No refresh token stored; nothing to refresh');
  }
  const generation = getSessionGeneration();
  let response: AxiosResponse<LoginResponse>;
  try {
    response = await apiClient.post<LoginResponse>(REFRESH_PATH, { refreshToken });
  } catch (error) {
    if (axios.isAxiosError(error) && error.response?.status === 401) {
      // Причину отказа сервер не называет, срок сессии вкладка проверяет сама.
      if (isSessionLimitReached(Date.now())) {
        markEndedBySessionLimit();
      }
      clearSession();
    }
    throw error;
  }
  if (getSessionGeneration() !== generation) {
    // Пока шёл /refresh, пользователь вышел: ответ не применяем, а новый refresh-токен гасим на сервере.
    void revokeRefreshToken(response.data?.refreshToken);
    throw new AuthError('SESSION_CLEARED', 'Session was cleared while the refresh was in flight');
  }
  try {
    return applyLoginResponse(response.data);
  } catch (error) {
    // Сессия уже сброшена, но новый refresh-токен ещё жив на сервере: гасим и его.
    void revokeRefreshToken(response.data?.refreshToken);
    throw error;
  }
};

/** Сетевую ошибку только логируем: локальный выход состоится в любом случае. */
export const revokeRefreshToken = async (refreshToken: string | null | undefined): Promise<void> => {
  if (typeof refreshToken !== 'string' || refreshToken.length === 0) {
    return;
  }
  try {
    await apiClient.post(LOGOUT_PATH, { refreshToken });
  } catch (error) {
    console.warn('[auth] logout request failed; local session is cleared anyway:', describeError(error));
  }
};

apiClient.interceptors.request.use((config) => {
  // Токен брать только из памяти, в localStorage его не класть.
  const token = getAccessToken();
  if (token && !isAuthEndpoint(config.url)) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response: AxiosResponse) => response,
  async (error: unknown) => {
    if (!axios.isAxiosError(error) || error.response?.status !== 401 || !error.config) {
      throw error;
    }
    const config = error.config as RetriableRequestConfig;

    if (isAuthEndpoint(config.url)) {
      throw error;
    }

    // Новый токен тоже получил 401: обновление не помогает, выходим.
    if (config._retried) {
      clearSession();
      throw error;
    }

    // Новый токен в заголовок повтора поставит интерсептор запроса.
    config._retried = true;
    try {
      await refreshSession();
    } catch {
      // Наружу отдаём исходную ошибку 401.
      throw error;
    }
    return apiClient.request(config);
  },
);
