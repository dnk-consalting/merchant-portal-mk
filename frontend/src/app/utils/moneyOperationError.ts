import axios from 'axios';

/**
 * declined — эквайер отказал, повтор безопасен. unknown — деньги могли уйти, повторять нельзя. Нет ответа или 5xx
 * (кроме 503) — считаем unknown.
 */
export type MoneyOperationOutcome = 'declined' | 'unknown';

export interface MoneyOperationFailure {
  outcome: MoneyOperationOutcome;
  message: string;
}

export const readMoneyOperationFailure = (
  error: unknown,
  fallbackMessage: string
): MoneyOperationFailure => {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined;
  const message = (axios.isAxiosError(error) ? error.response?.data?.message : undefined)
    || fallbackMessage;

  // 503 — запрос к эквайеру не ушёл, деньги не двигались, повтор безопасен.
  return {
    outcome: status === undefined || (status >= 500 && status !== 503) ? 'unknown' : 'declined',
    message,
  };
};
