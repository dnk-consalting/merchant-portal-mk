import type { TransactionActions } from './transaction';
/** Копия EcomStatusResolver.EcomStatus. Новый статус добавить и сюда, иначе он станет null. */
export const ECOM_STATUSES = [
  'PENDING',
  'AUTHORIZED',
  'SUCCESS',
  'PARTIALLY_PAID',
  'FAILED',
  'PARTIALLY_REFUNDED',
  'REFUNDED',
  'CANCELED',
] as const;

export type EcomStatus = (typeof ECOM_STATUSES)[number];

/** Незнакомое значение — null, ничего не подставлять. */
export const parseEcomStatus = (raw: unknown): EcomStatus | null => {
  if (typeof raw !== 'string') {
    return null;
  }
  if ((ECOM_STATUSES as readonly string[]).includes(raw)) {
    return raw as EcomStatus;
  }
  console.warn(`[ecom] неизвестный статус заказа: "${raw}"`);
  return null;
};

/** Вид операции определяет бэкенд, коды провайдера приходят рядом. */
export const ECOM_OPERATION_KINDS = ['AUTHORIZATION', 'CAPTURE', 'PURCHASE', 'REVERSAL', 'REFUND', 'UNKNOWN'] as const;

export type EcomOperationKind = (typeof ECOM_OPERATION_KINDS)[number];

export interface EcomOperation {
  /** 18 цифр, только строкой: в числе потеряются последние знаки. */
  tranId: string | null;
  at: Date | null;
  kind: EcomOperationKind;
  type: string | null;
  phase: string | null;
  voidKind: string | null;
  authKind: string | null;
  resultCode: string | null;
  amount: number | null;
  /** Сколько списано: у авторизации 0, у возврата и отмены покупки — с минусом. */
  clearAmount: number | null;
  currency: string | null;
  rrn: string | null;
}

/** Заказ со всей историей операций. */
export interface EcomOrder {
  orderId: string;
  merchantRid: string | null;
  merchantTitle: string | null;
  /** Бывает пустым, ничем не подменять. */
  ridByMerchant: string | null;
  status: EcomStatus | null;
  statusRaw: string | null;
  providerStatus: string | null;
  providerPrevStatus: string | null;
  amount: number | null;
  capturedAmount: number;
  refundedAmount: number;
  currency: string | null;
  description: string | null;
  createdAt: Date | null;
  lastOperationAt: Date | null;
  cardMask: string | null;
  rrn: string | null;
  /** Код ответа последней операции — только когда одобренных не было. */
  declineCode: string | null;
  operations: EcomOperation[];
  /** Только в карточке заказа; у заказа портала их нет. */
  actions?: TransactionActions;
  /** Заказ завёл портал: возврат и списание идут через эту операцию pbl. */
  portalTransactionId?: string;
}

export interface EcomPage {
  content: EcomOrder[];
  /** `null` — страница последняя. */
  nextCursor: string | null;
}

/** Суммы одной валюты: разные валюты не складываются. */
export interface EcomCurrencyTotal {
  currency: string | null;
  capturedAmount: number;
  refundedAmount: number;
}

export interface EcomStats {
  orderCount: number;
  statusCounts: Record<EcomStatus, number>;
  totals: EcomCurrencyTotal[];
}

/** Мерчант для фильтра выписки. Если терминала у него в справочнике нет, есть только название. */
export interface EcomTerminal {
  merchantRid: string;
  title: string | null;
  login: string | null;
  terminalRid: string | null;
}

/** Заказы и деньги те же, что во вкладке E-commerce; суммы — по валютам. */
export interface EcomDashboardTotals {
  currency: string | null;
  orderCount: number;
  paidCount: number;
  capturedAmount: number;
  refundedAmount: number;
  netAmount: number;
  averagePaidAmount: number;
}

export interface EcomDashboard {
  window: { from: string; to: string; zone: string };
  totals: EcomDashboardTotals[];
  statusCounts: Record<EcomStatus, number>;
  /** Сутки в поясе отчёта; дни без оплат приходят с нулями. */
  dailyTotals: { date: string; currency: string | null; netAmount: number; orderCount: number }[];
  topTerminals: {
    currency: string | null;
    merchantRid: string | null;
    login: string | null;
    terminalRid: string | null;
    title: string | null;
    netAmount: number;
    orderCount: number;
  }[];
}

/** SMS — списание сразу, DMS — холд и отдельное списание. */
export const ECOM_PAYMENT_TYPES = ['SMS', 'DMS'] as const;

export type EcomPaymentType = (typeof ECOM_PAYMENT_TYPES)[number];

/** Период обязателен, считается по дате создания заказа. Все фильтры применяет сервер. */
export interface EcomQuery {
  dateFrom: Date;
  dateTo: Date;
  merchantRids: string[];
  minAmount: string;
  maxAmount: string;
  query: string;
  status: EcomStatus | null;
  paymentType: EcomPaymentType | null;
}
