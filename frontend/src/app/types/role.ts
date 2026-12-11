/**
 * Копия ролей пользователей из Role в common. Новую роль добавить сюда и в auth/routeAccess.ts, иначе пользователь с
 * ней не войдёт. API_CLIENT сюда не добавлять: это программа мерчанта, в портал она не входит.
 */
export const ROLES = [
  'SYSTEM_ADMIN',
  'COMPANY_HEAD',
  'COMPANY_MANAGER',
  'COMPANY_EMPLOYEE',
  'AUDITOR',
] as const;

export type Role = (typeof ROLES)[number];

/**
 * Сравнение точное: с другим регистром 'system_admin' стал бы администратором. null — роль незнакома, во входе
 * отказать.
 */
export const parseRole = (raw: unknown): Role | null => {
  if (typeof raw !== 'string') {
    return null;
  }
  return (ROLES as readonly string[]).includes(raw) ? (raw as Role) : null;
};
