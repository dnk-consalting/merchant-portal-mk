/**
 * Копия TransactionStatus из pbl. Новый статус добавить и сюда, но «на будущее» не добавлять: tsc перестанет
 * ловить ошибки.
 */
export const TRANSACTION_STATUSES = [
  'PENDING',
  'AUTHORIZED',
  'SUCCESS',
  'FAILED',
  'PARTIALLY_REFUNDED',
  'REFUNDED',
] as const;

export type TransactionStatus = (typeof TRANSACTION_STATUSES)[number];

/** Сравнение точное. Значение по умолчанию не подставлять: незнакомый статус стал бы «успешным». */
export const parseTransactionStatus = (raw: unknown): TransactionStatus | null => {
  if (typeof raw !== 'string') {
    if (raw !== null && raw !== undefined) {
      console.warn('[transactions] статус не строка:', raw);
    }
    return null;
  }
  if ((TRANSACTION_STATUSES as readonly string[]).includes(raw)) {
    return raw as TransactionStatus;
  }
  console.warn(`[transactions] неизвестный статус транзакции: "${raw}"`);
  return null;
};

/** Копия PaymentType из pbl. */
export const PAYMENT_METHODS = ['SMS', 'DMS'] as const;

export type PaymentMethod = (typeof PAYMENT_METHODS)[number];

export const parsePaymentMethod = (raw: unknown): PaymentMethod | null => {
  if (typeof raw !== 'string') {
    return null;
  }
  if ((PAYMENT_METHODS as readonly string[]).includes(raw)) {
    return raw as PaymentMethod;
  }
  console.warn(`[transactions] неизвестный тип платежа: "${raw}"`);
  return null;
};

/** Копия MoneyActionReason из pbl. Новую причину добавить сюда и в переводы на трёх языках. */
export const MONEY_ACTION_REASONS = [
  'NO_RIGHTS',
  'TERMINAL_NOT_IN_PORTAL',
  'NO_PROVIDER_CREDENTIALS',
  'FULLY_REFUNDED',
  'CAPTURE_FIRST',
  'ALREADY_CAPTURED',
  'CAPTURED_UNKNOWN',
  'OUTCOME_UNKNOWN',
  'IN_PROGRESS',
] as const;

export type MoneyActionReason = (typeof MONEY_ACTION_REASONS)[number];

const parseFrom = <T extends string>(values: readonly T[], raw: unknown, what: string): T | null => {
  if (typeof raw !== 'string') {
    return null;
  }
  if ((values as readonly string[]).includes(raw)) {
    return raw as T;
  }
  console.warn(`[transactions] неизвестный ${what}: "${raw}"`);
  return null;
};

export const parseMoneyActionReason = (raw: unknown): MoneyActionReason | null =>
  parseFrom(MONEY_ACTION_REASONS, raw, 'код причины');

export const MONEY_OPERATION_KINDS = ['CAPTURE', 'REFUND'] as const;
export type MoneyOperationKind = (typeof MONEY_OPERATION_KINDS)[number];
export const parseMoneyOperationKind = (raw: unknown): MoneyOperationKind | null =>
  parseFrom(MONEY_OPERATION_KINDS, raw, 'вид денежной операции');

export const MONEY_OPERATION_STATES = ['IN_PROGRESS', 'UNKNOWN'] as const;
export type MoneyOperationState = (typeof MONEY_OPERATION_STATES)[number];
export const parseMoneyOperationState = (raw: unknown): MoneyOperationState | null =>
  parseFrom(MONEY_OPERATION_STATES, raw, 'состояние денежной операции');

/** Активна ли кнопка, решает сервер, здесь правил не повторять. reason === null у выключенной — причина незнакома. */
export interface MoneyAction {
  enabled: boolean;
  reason: MoneyActionReason | null;
  /** Наибольшая сумма, только у активной кнопки. */
  maxAmount?: number;
}

/** Возврат или списание без записанного исхода: пока оно есть, обе кнопки выключены. */
export interface UnresolvedMoneyOperation {
  kind: MoneyOperationKind | null;
  amount: number;
  state: MoneyOperationState | null;
  startedAt?: Date;
  startedBy: string;
  /** Отметить итог может только SYSTEM_ADMIN и только при неизвестном исходе. */
  resolvable: boolean;
}

/** null — кнопки нет по смыслу, например списания у SMS. */
export interface TransactionActions {
  refund: MoneyAction | null;
  capture: MoneyAction | null;
  unresolved: UnresolvedMoneyOperation | null;
}

/** Только события, записанные на сервере. */
export interface StatusHistoryEntry {
  /** `CREATED`, `CAPTURED`, `REFUNDED` или `STATUS`. */
  type: string;
  status: TransactionStatus | null;
  statusRaw?: string;
  timestamp: Date;
  /** Только у списания и возврата. */
  amount?: number;
  /** Номер операции у эквайера, пригодится в споре. */
  acquirerReference?: string;
  note?: string;
}

/** Только поля, которые отдаёт сервер; выдуманных не добавлять. */
export interface Transaction {
  id: string;
  paymentLinkId?: string;
  /** Нет даты — пусто, «сейчас» не подставлять. */
  timestamp?: Date;
  /** Имя плательщика; пусто — не записано. */
  customer: string;
  customerEmail: string;
  customerPhone?: string;
  amount: number;
  /** Сколько списано по DMS; у SMS и несписанных холдов пусто. Вернуть можно не больше этой суммы, а не amount. */
  capturedAmount?: number;
  refundedAmount?: number;
  currency: string;
  status: TransactionStatus | null;
  /** Исходный статус, показываем его, когда status === null. */
  statusRaw?: string;
  paymentMethod: PaymentMethod | null;
  description: string;
  // merchantOrderId здесь нет намеренно: у ссылок портала он пуст.
  cardLast4?: string;
  cardNumberMasked?: string;
  rrn?: string;
  approvalCode?: string;
  ridByMerchant?: string;
  providerOrderId?: string;
  terminalId?: number;
  /** В операции его нет, берём из списка терминалов по terminalId. */
  terminalLogin?: string;
  /** Номер терминала у провайдера, в подписи важнее логина. */
  terminalRid?: string;
  clientIp?: string;
  userAgent?: string;
  /** Причина словами эквайера, только у FAILED. */
  failureReason?: string;
  statusHistory: StatusHistoryEntry[];
  terminalName?: string;
  /** В списках не приходит, только у одной операции. */
  actions?: TransactionActions;
}
