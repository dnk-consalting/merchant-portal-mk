/** Копия правил PasswordConstraintValidator, чтобы показать ошибку до запроса. Решает сервер. */
const SPECIAL = /[!@#$%^&*()_+\-=[\]{};':"\\|,.<>/?]/;

export const meetsPasswordPolicy = (password: string): boolean =>
  password.length >= 12
  && /[a-z]/.test(password)
  && /[A-Z]/.test(password)
  && /[0-9]/.test(password)
  && SPECIAL.test(password);
