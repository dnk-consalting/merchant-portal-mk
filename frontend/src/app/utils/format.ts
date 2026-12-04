import type { PaymentMethod } from '../types/transaction';

/** Без валюты — просто число: AZN не подставлять, а Intl.NumberFormat с пустой валютой уронит страницу. */
export function formatCurrency(amount: number | null | undefined, currency?: string | null): string {
  const value = typeof amount === 'number' && Number.isFinite(amount) ? amount : 0;
  if (!currency) {
    return new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(value);
  }
  try {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency }).format(value);
  } catch {
    // Незнакомый код валюты показываем рядом с числом как есть.
    return `${value.toFixed(2)} ${currency}`;
  }
}

export function formatDateTime(date: Date | null | undefined): string {
  if (!date || isNaN(new Date(date).getTime())) return '—';
  const d = new Date(date);
  const day = String(d.getDate()).padStart(2, '0');
  const month = String(d.getMonth() + 1).padStart(2, '0');
  const year = String(d.getFullYear()).slice(-2);
  const hours = String(d.getHours()).padStart(2, '0');
  const minutes = String(d.getMinutes()).padStart(2, '0');

  return `${day}.${month}.${year} ${hours}:${minutes}`;
}

/** null — тип незнаком, SMS вместо него не подставлять. */
export function getPaymentMethodLabel(method: PaymentMethod | null | undefined): string {
  switch (method) {
    case 'SMS':
      return 'SMS (Single)';
    case 'DMS':
      return 'DMS (Two-Stage)';
    default:
      return '—';
  }
}
