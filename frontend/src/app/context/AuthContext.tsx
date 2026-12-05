import React, { createContext, useCallback, useContext, useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { Box, CircularProgress } from '@mui/material';
import {
  MFA_SETUP_PATH,
  MFA_VERIFY_PATH,
  apiClient,
  describeError,
  refreshSession,
  revokeRefreshToken,
} from '../api/client';
import {
  AuthError,
  applyLoginResponse,
  clearSession,
  getAccessToken,
  getRefreshToken,
  getUser,
  isIdleExpired,
  markActivity,
  markEndedByIdle,
  subscribe,
  type LoginResponse,
  type UserProfile,
} from '../auth/session';
import { useIdleLogout } from '../auth/idle';

export type { UserProfile } from '../auth/session';

/** Пароль верен, но сессии нет, пока не введён код второго фактора. */
export interface MfaStep {
  mfaToken: string;
  /** Второй фактор не подключён: сначала setupMfa, первый верный код его подтвердит. */
  setupRequired: boolean;
}

/**
 * Сессию начинает только complete(): начни раньше, и пользователь уйдёт со страницы входа, не увидев резервных
 * кодов.
 */
export interface MfaVerification {
  backupCodes: string[] | null;
  backupCodesLeft: number | null;
  /** Может бросить AuthError, как и вход. */
  complete: () => void;
}

/** Секрет нужен только на время подключения, нигде его не сохранять. */
export interface MfaSetup {
  secret: string;
  otpauthUri: string;
}

interface AuthContextType {
  user: UserProfile | null;
  /** Срок токена здесь не проверяем: истёкший поймает обработка 401. */
  isAuthenticated: boolean;
  /** null — сессия началась, иначе нужен второй фактор. Вход не состоялся — AuthError. */
  login: (email: string, password: string) => Promise<MfaStep | null>;
  /** После смены пароля сразу вход, тоже через второй фактор. */
  changePassword: (email: string, currentPassword: string, newPassword: string) => Promise<MfaStep | null>;
  setupMfa: (mfaToken: string) => Promise<MfaSetup>;
  /** Код из приложения или резервный. Сессию начинает complete() результата. */
  verifyMfa: (mfaToken: string, code: string, email: string) => Promise<MfaVerification>;
  logout: () => Promise<void>;
}

// Без токена шага войти нельзя.
const mfaStepOf = (data: LoginResponse | undefined): MfaStep | null => {
  if (data?.mfaRequired !== true) {
    return null;
  }
  if (typeof data.mfaToken !== 'string' || data.mfaToken.length === 0) {
    throw new AuthError('MALFORMED_RESPONSE', 'Second-factor step without a token; login refused');
  }
  return { mfaToken: data.mfaToken, setupRequired: data.mfaSetupRequired === true };
};

const AuthContext = createContext<AuthContextType | undefined>(undefined);

const RestoringSession = () => (
  <Box sx={{ display: 'flex', justifyContent: 'center', alignItems: 'center', height: '100vh' }}>
    <CircularProgress size={60} />
  </Box>
);

// Само состояние живёт в auth/session.ts.
export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const user = useSyncExternalStore(subscribe, getUser);

  // После перезагрузки ждём /refresh и показываем загрузку, чтобы не мелькала форма входа.
  const [restoring, setRestoring] = useState<boolean>(() => getUser() === null && getRefreshToken() !== null);

  useEffect(() => {
    if (!restoring) {
      return;
    }
    let active = true;
    // Вкладку открыли после простоя: сессию не восстанавливаем, а гасим и на сервере.
    if (isIdleExpired(Date.now())) {
      const staleToken = getRefreshToken();
      markEndedByIdle();
      clearSession();
      void revokeRefreshToken(staleToken);
      setRestoring(false);
      return;
    }
    refreshSession()
      .catch((error: unknown) => {
        // Отказ уже сбросил сессию, а при сетевой ошибке refresh-токен остался до следующей попытки.
        console.warn('[auth] session restore failed:', describeError(error));
      })
      .finally(() => {
        if (active) {
          setRestoring(false);
        }
      });
    return () => {
      active = false;
    };
  }, [restoring]);

  const startSession = useCallback((response: { data: LoginResponse }, email: string) => {
    // Новый вход перезапишет старый refresh-токен: гасим его на сервере, иначе он останется живым.
    const previous = getRefreshToken();
    try {
      applyLoginResponse(response.data, email);
    } catch (error) {
      // Вход отклонён, но сервер уже выдал refresh-токен: гасим его.
      void revokeRefreshToken(response.data?.refreshToken);
      throw error;
    }
    if (previous !== null && previous !== response.data.refreshToken) {
      void revokeRefreshToken(previous);
    }
    // Отсчёт простоя начинается со входа.
    markActivity(Date.now());
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    const response = await apiClient.post<LoginResponse>('/api/v1/auth/login', { username: email, password });
    // Пароль задал не владелец: сессии не будет, пока он его не сменит.
    if (response.data?.passwordChangeRequired === true) {
      throw new AuthError('PASSWORD_CHANGE_REQUIRED', 'The password must be changed before a session starts');
    }
    const step = mfaStepOf(response.data);
    if (step === null) {
      startSession(response, email);
    }
    return step;
  }, [startSession]);

  const changePassword = useCallback(async (email: string, currentPassword: string, newPassword: string) => {
    const response = await apiClient.post<LoginResponse>('/api/v1/auth/change-password',
      { username: email, currentPassword, newPassword });
    const step = mfaStepOf(response.data);
    if (step === null) {
      startSession(response, email);
    }
    return step;
  }, [startSession]);

  const setupMfa = useCallback(async (mfaToken: string) => {
    const response = await apiClient.post<MfaSetup>(MFA_SETUP_PATH, { mfaToken });
    const { secret, otpauthUri } = response.data ?? {};
    if (typeof secret !== 'string' || secret.length === 0 || typeof otpauthUri !== 'string' || otpauthUri.length === 0) {
      throw new AuthError('MALFORMED_RESPONSE', 'Second-factor set-up without a secret');
    }
    return { secret, otpauthUri };
  }, []);

  const verifyMfa = useCallback(async (mfaToken: string, code: string, email: string) => {
    const response = await apiClient.post<LoginResponse>(MFA_VERIFY_PATH, { mfaToken, code });
    const { backupCodes, backupCodesLeft } = response.data ?? {};
    return {
      backupCodes: Array.isArray(backupCodes) && backupCodes.every(c => typeof c === 'string') ? backupCodes : null,
      backupCodesLeft: typeof backupCodesLeft === 'number' ? backupCodesLeft : null,
      complete: () => startSession(response, email),
    };
  }, [startSession]);

  const logout = useCallback(async () => {
    const refreshToken = getRefreshToken();
    // Выходим сразу, не дожидаясь сети; на сервере токен гасим следом.
    clearSession();
    if (refreshToken !== null) {
      await revokeRefreshToken(refreshToken);
    }
  }, []);

  const isAuthenticated = user !== null && getAccessToken() !== null;
  const logoutAfterIdle = useCallback(() => {
    markEndedByIdle();
    void logout();
  }, [logout]);
  useIdleLogout(isAuthenticated, logoutAfterIdle);

  const value = useMemo<AuthContextType>(() => ({
    user,
    isAuthenticated,
    login,
    changePassword,
    setupMfa,
    verifyMfa,
    logout,
  }), [user, isAuthenticated, login, changePassword, setupMfa, verifyMfa, logout]);

  if (restoring) {
    return <RestoringSession />;
  }

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
};

export const useAuth = (): AuthContextType => {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
};
