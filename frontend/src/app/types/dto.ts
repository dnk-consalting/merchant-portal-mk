export interface CompanyDto {
  id: string;
  name: string;
  status?: 'ACTIVE' | 'INACTIVE' | 'DISABLED';
  /** Приходит только SYSTEM_ADMIN. Пароля в ответе нет. */
  providerLogin?: string | null;
  /** VÖEN продавца на чеке; null, пока не задан. */
  taxId?: string | null;
  createdAt?: string;
}

/** Терминалы не удаляются, а блокируются. */
export const TERMINAL_STATUSES = ['ACTIVE', 'BLOCKED'] as const;

export type TerminalStatus = (typeof TERMINAL_STATUSES)[number];

export interface TerminalDto {
  id: number;
  name: string;
  login: string;
  /** Номер у провайдера, основная подпись; у старых терминалов пуст. */
  terminalRid?: string | null;
  /** Терминал из справочника: его название меняет только провайдер. */
  providerLinked?: boolean;
  companyId: string;
  /** Необязательное намеренно: терминал без статуса не прячем. */
  status?: TerminalStatus;
  /** Разрешены ли DMS-ссылки; меняет только SYSTEM_ADMIN. */
  dmsAllowed?: boolean;
  createdAt?: string;
}

/** Короткий список терминалов для выбора и подписей. */
export interface TerminalOptionDto {
  id: number;
  name: string;
  /** Подпись терминала, если нет terminalRid. */
  login: string;
  /** Номер у провайдера, в подписи важнее логина. */
  terminalRid?: string | null;
  /** Необязательное намеренно: терминал без статуса не прячем. */
  status?: TerminalStatus;
  /** По ней администратор выбирает терминалы сотрудника. */
  companyId?: string | null;
  /** Разрешены ли DMS-ссылки; если нет, форма ссылки гасит DMS. */
  dmsAllowed?: boolean;
}

// Терминал без статуса считаем активным, иначе форма ссылки останется пустой без объяснения.
export const isTerminalActive = (terminal: Pick<TerminalDto, 'status'>): boolean =>
  terminal.status !== 'BLOCKED';

/** Мерчанты логина компании, ещё не заведённые у нас: rid — код мерчанта, terminalRid — номер терминала. */
export interface ProviderTerminalOption {
  rid: string;
  title: string | null;
  login: string | null;
  terminalRid: string;
}

/** login — с префиксом, merchants — его активные мерчанты. */
export interface ProviderLoginOption {
  login: string;
  merchants: string[];
}

/** Итог обновления справочника логинов. */
export interface ProviderLoginSyncOutcome {
  applied: boolean;
  logins: number;
  links: number;
  skippedBecause: string | null;
}

/** Верхние поля — про терминалы, logins — про логины. */
export interface ProviderTerminalSyncOutcome {
  applied: boolean;
  seen: number;
  ambiguous: number;
  disabled: number;
  skippedBecause: string | null;
  logins?: ProviderLoginSyncOutcome | null;
}

export interface UserDto {
  id: string;
  username: string;
  fullName?: string;
  role: 'SYSTEM_ADMIN' | 'COMPANY_HEAD' | 'COMPANY_MANAGER' | 'COMPANY_EMPLOYEE' | 'AUDITOR';
  companyId?: string;
  status?: string;
  createdAt?: string;
  /** Пароль задал не владелец и ещё не сменил его при входе. */
  passwordChangeRequired?: boolean;
  /** Сотрудник видит только эти терминалы; у остальных ролей пусто. */
  terminalIds?: number[];
  /** Может ли создавать DMS-ссылки; у ролей вне компании всегда true. */
  dmsLinksAllowed?: boolean;
  /** Второй фактор подключён и подтверждён первым кодом. */
  mfaEnabled?: boolean;
}

export interface AuditLogDto {
  id?: string | number;
  action: string;
  performedBy?: string;
  companyId?: string;
  entityType?: 'COMPANY' | 'TERMINAL' | 'USER' | 'AUTH' | 'PAYMENT_LINK' | 'TRANSACTION' | 'AUDIT_LOG' | string;
  entityId?: string;
  details?: string;
  clientIp?: string | null;
  outcome?: 'SUCCESS' | 'DENIED' | 'UNRESOLVED' | 'DECLINED';
  /** По нему ищут строки логов сервиса; у старых записей его нет. */
  traceId?: string | null;
  createdAt?: string;
}

/** Деньги всегда с валютой: разные валюты складывать нельзя. */
export interface DashboardSummary {
  window: { from: string; to: string; zone: string };
  totals: DashboardCurrencyTotals[];
  statusBreakdown: { status: string; count: number }[];
  dailyTotals: { date: string; currency: string; netAmount: string; transactionCount: number }[];
  hourlyTotals: { hour: number; transactionCount: number }[];
  topTerminals: DashboardTerminalTotal[];
  paymentLinks: {
    total: number;
    byPaymentType: { paymentType: string; count: number }[];
    byUsageType: { usageType: string; count: number }[];
    byStatus: { status: string; count: number }[];
  };
  /** Ссылки, созданные в периоде, и до какого шага они дошли. Цифры недавнего периода ещё вырастут. */
  linkFunnel: { created: number; opened: number; paymentStarted: number; paid: number };
  /** Только одноразовые ссылки: от создания до начала удачной попытки. Медианы нет — null, не ноль. */
  timeToPay: {
    paidLinks: number;
    medianSeconds: number | null;
    buckets: { range: string; count: number }[];
  };
}

/** Порядок как в ответе сервера. */
export type TimeToPayRange = 'UP_TO_1_HOUR' | 'UP_TO_1_DAY' | 'UP_TO_7_DAYS' | 'OVER_7_DAYS';

const TIME_TO_PAY_RANGES: readonly TimeToPayRange[] = ['UP_TO_1_HOUR', 'UP_TO_1_DAY', 'UP_TO_7_DAYS', 'OVER_7_DAYS'];

export function parseTimeToPayRange(value: string): TimeToPayRange | null {
  return (TIME_TO_PAY_RANGES as readonly string[]).includes(value) ? (value as TimeToPayRange) : null;
}

export interface DashboardCurrencyTotals {
  currency: string;
  transactionCount: number;
  paidCount: number;
  failedCount: number;
  pendingCount: number;
  refundedCount: number;
  paidAmount: string;
  refundedAmount: string;
  netAmount: string;
  averagePaidAmount: string;
}

export interface DashboardTerminalTotal {
  currency: string;
  terminalId: number;
  /** Номер у провайдера, основная подпись. */
  terminalRid?: string | null;
  /** Подпись, если номера нет; null — терминала уже нет. */
  terminalLogin: string | null;
  /** null — терминала уже нет, название не выдумывать. */
  terminalName: string | null;
  netAmount: string;
  transactionCount: number;
}

/** Клиент внешнего API — программа мерчанта. Секрета в этом ответе нет. */
export interface ApiClientDto {
  id: string;
  /** Не секрет: под ним клиент записан в журнале. */
  clientId: string;
  name: string;
  companyId: string;
  /** ACTIVE или REVOKED; отозванного вернуть нельзя. */
  status: string;
  dmsLinksAllowed: boolean;
  terminalIds: number[];
  createdBy?: string | null;
  createdAt?: string;
  secretChangedAt?: string;
  revokedAt?: string | null;
}

/** Секрет приходит один раз — при выпуске и при замене. В хранилище браузера его не класть. */
export interface ApiClientSecretDto {
  client: ApiClientDto;
  clientSecret: string;
}
