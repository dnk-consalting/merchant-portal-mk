import { apiClient } from '../api/client';

/**
 * REJECTED — логин и пароль подошли, но заказ не разрешён. UNREACHABLE — провайдер не ответил, о терминале это
 * ничего не говорит.
 */
export type TerminalCheckOutcome = 'OK' | 'INVALID_CREDENTIALS' | 'REJECTED' | 'UNREACHABLE';

export interface TerminalCheckResponse {
  outcome: TerminalCheckOutcome;
  providerErrorCode?: string | null;
  message?: string | null;
}

/** Логин и пароль компании остаются на сервере. */
export const checkExistingTerminal = async (terminalId: number): Promise<TerminalCheckResponse> => {
  const res = await apiClient.post<TerminalCheckResponse>(`/api/v1/acquiring/terminal-checks/${terminalId}`);
  return res.data;
};

export const checkSeverity = (outcome: TerminalCheckOutcome): 'success' | 'error' | 'warning' =>
  outcome === 'OK' ? 'success' : outcome === 'UNREACHABLE' ? 'warning' : 'error';
