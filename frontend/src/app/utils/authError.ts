import axios from 'axios';

/** Копия AuthErrorCode из auth. Незнакомый код показываем текстом сервера. */
export const AUTH_ERROR_CODES = [
  'INVALID_CREDENTIALS',
  'ACCOUNT_LOCKED',
  'ACCOUNT_NOT_ACTIVE',
  'INVALID_CODE',
  'INVALID_RESET_LINK',
  'PASSWORD_RECENTLY_USED',
  'TOO_MANY_ATTEMPTS',
  'INVALID_SIGN_IN_STEP',
  'MFA_NOT_SET_UP',
] as const;

export type AuthErrorCode = typeof AUTH_ERROR_CODES[number];

export const parseAuthErrorCode = (value: unknown): AuthErrorCode | null =>
  typeof value === 'string' && (AUTH_ERROR_CODES as readonly string[]).includes(value)
    ? (value as AuthErrorCode)
    : null;

export interface AuthFailure {
  text: string;
  /** Сколько ещё заблокирована учётка; у других отказов null. */
  retryInMinutes: number | null;
}

export const NO_ERROR: AuthFailure = { text: '', retryInMinutes: null };

/** null — нет ни кода, ни текста, экран покажет общую фразу. */
export const readAuthFailure = (
  err: unknown,
  messages: Record<AuthErrorCode, string>
): AuthFailure | null => {
  if (!axios.isAxiosError(err) || !err.response) return null;
  const data = err.response.data;
  const code = parseAuthErrorCode(data?.code);
  if (code !== null) {
    return {
      text: messages[code],
      retryInMinutes: code === 'ACCOUNT_LOCKED' ? retryInMinutes(err.response.headers?.['retry-after']) : null,
    };
  }
  const serverText = data?.message || data?.error;
  return typeof serverText === 'string' && serverText ? { text: serverText, retryInMinutes: null } : null;
};

// Только секунды: дату в Retry-After сервер не шлёт.
const retryInMinutes = (header: unknown): number | null => {
  if (typeof header !== 'string' || !/^\d+$/.test(header.trim())) return null;
  const seconds = Number(header.trim());
  return seconds > 0 ? Math.ceil(seconds / 60) : null;
};
