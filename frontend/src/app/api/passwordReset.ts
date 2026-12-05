import {
  PASSWORD_RESET_CONFIG_PATH,
  PASSWORD_RESET_CONFIRM_PATH,
  PASSWORD_RESET_REQUEST_PATH,
  apiClient,
} from './client';

/** Сроки берём только из ответа сервера. */
export interface PasswordResetConfig {
  enabled: boolean;
  linkTtlMinutes: number;
  resendAfterMinutes: number;
}

const DISABLED: PasswordResetConfig = { enabled: false, linkTtlMinutes: 0, resendAfterMinutes: 0 };

/** Непонятный ответ — считаем функцию выключенной и ссылку «Забыли пароль?» не показываем. */
export const parsePasswordResetConfig = (data: unknown): PasswordResetConfig => {
  if (typeof data !== 'object' || data === null) return DISABLED;
  const { enabled, linkTtlMinutes, resendAfterMinutes } = data as Record<string, unknown>;
  if (enabled !== true || typeof linkTtlMinutes !== 'number' || typeof resendAfterMinutes !== 'number') {
    return DISABLED;
  }
  return { enabled: true, linkTtlMinutes, resendAfterMinutes };
};

export const getPasswordResetConfig = async (): Promise<PasswordResetConfig> => {
  const response = await apiClient.get<unknown>(PASSWORD_RESET_CONFIG_PATH);
  return parsePasswordResetConfig(response.data);
};

/** Ответ одинаков для любого логина, и экран не должен показывать разницу. */
export const requestPasswordReset = async (username: string): Promise<void> => {
  await apiClient.post(PASSWORD_RESET_REQUEST_PATH, { username });
};

export const confirmPasswordReset = async (token: string, newPassword: string, code: string): Promise<void> => {
  await apiClient.post(PASSWORD_RESET_CONFIRM_PATH, { token, newPassword, code });
};
