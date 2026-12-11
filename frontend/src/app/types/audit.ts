/** Копия AuditAction и AuditEntity из common. Новое значение добавить сюда и в переводы auditLogs. */
export const AUDIT_ACTIONS = [
  'CREATE', 'READ', 'UPDATE', 'DELETE', 'LIST', 'BLOCK', 'UNBLOCK', 'LOGIN', 'LOGOUT', 'LOCKOUT',
  'RATE_LIMIT', 'TOKEN_REUSE', 'PASSWORD_CHANGE', 'CAPTURE', 'REFUND', 'CANCEL', 'RESOLVE', 'STATUS_CHANGE',
  'START', 'STOP', 'EXPORT', 'VERIFY', 'MFA_ENROLL', 'MFA_RESET',
  'MFA_BACKUP_CODES', 'PASSWORD_RESET_REQUEST', 'PASSWORD_RESET', 'SECRET_CHANGE',
] as const;

export type AuditActionCode = (typeof AUDIT_ACTIONS)[number];

export const AUDIT_ENTITIES = [
  'COMPANY', 'TERMINAL', 'USER', 'AUTH', 'PAYMENT_LINK', 'TRANSACTION', 'PROVIDER_ORDER', 'AUDIT_LOG', 'SERVICE',
  'API_CLIENT',
] as const;

export type AuditEntityCode = (typeof AUDIT_ENTITIES)[number];

/** Копия AuditIntegrityReport.Problem.kind с бэкенда. */
export const INTEGRITY_PROBLEM_KINDS = [
  'RECORD_CHANGED', 'RECORD_DELETED', 'LINKS_MISSING', 'TIME_CHANGED', 'HEAD_MISMATCH', 'RECORDS_OUTSIDE_CHAIN',
] as const;

export type IntegrityProblemKind = (typeof INTEGRITY_PROBLEM_KINDS)[number];

export interface AuditIntegrityReport {
  intact: boolean;
  checkedRecords: number;
  headSeq: number;
  chainStartedAt: string | null;
  notCovered: number;
  unsealedRecords: number;
  problems: { kind: string; seq: number | null; auditId: string | null; detail: string }[];
  problemsTruncated: boolean;
  verifiedAt: string;
}
