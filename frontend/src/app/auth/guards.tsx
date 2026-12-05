import React from 'react';
import { Navigate, useLocation } from 'react-router';
import { useAuth } from '../context/AuthContext';
import type { Role } from '../types/role';
import { ForbiddenPage } from '../pages/ForbiddenPage';

// Запоминаем адрес, чтобы после входа вернуть на ту же страницу.
export const ProtectedRoute = ({ children }: { children: React.ReactNode }) => {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  if (!isAuthenticated) {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }
  return <>{children}</>;
};

export const PublicOnlyRoute = ({ children }: { children: React.ReactNode }) => {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  if (isAuthenticated) {
    return <Navigate to={returnPathFrom(location.state)} replace />;
  }
  return <>{children}</>;
};

/** Только свой относительный путь: на чужой сайт после входа уводить нельзя. */
export const returnPathFrom = (state: unknown): string => {
  const from = (state as { from?: unknown } | null)?.from;
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') && from !== '/login' ? from : '/';
};

interface RoleRouteProps {
  /** Роли брать из auth/routeAccess.ts, не писать на месте. */
  allow: readonly Role[];
  children: React.ReactNode;
}

/** Нет прав — страница «нет доступа», а не форма входа. Это только удобство: права проверяет бэкенд. */
export const RoleRoute = ({ allow, children }: RoleRouteProps) => {
  const { user } = useAuth();
  if (!user || !allow.includes(user.role)) {
    return <ForbiddenPage />;
  }
  return <>{children}</>;
};
