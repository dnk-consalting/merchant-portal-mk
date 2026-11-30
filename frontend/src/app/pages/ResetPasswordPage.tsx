import React, { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import axios from 'axios';
import {
  Alert,
  Box,
  Button,
  CircularProgress,
  IconButton,
  InputAdornment,
  Paper,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { Visibility as VisibilityIcon, VisibilityOff as VisibilityOffIcon } from '@mui/icons-material';
import { confirmPasswordReset } from '../api/passwordReset';
import { meetsPasswordPolicy } from '../utils/password';
import { NO_ERROR, readAuthFailure, type AuthFailure } from '../utils/authError';
import { LockedRetryIn } from '../components/LockedRetryIn';
import { useLanguage } from '../context/LanguageContext';
import logoUrl from '../assets/millikart-logo.png';

// Токен ссылки — во фрагменте адреса: браузер не шлёт его серверу и не кладёт в Referer (Р-144).
const tokenFromHash = (hash: string): string | null => {
  const token = new URLSearchParams(hash.replace(/^#/, '')).get('token');
  return token && /^[A-Za-z0-9_-]{16,128}$/.test(token) ? token : null;
};

// Смена пароля по ссылке из письма и коду второго фактора (Р-144). Сессии не выдаёт: после смены — обычный вход.
export const ResetPasswordPage: React.FC = () => {
  const navigate = useNavigate();
  const { tObj } = useLanguage();
  // Читается один раз, до того как эффект ниже сотрёт фрагмент из адреса.
  const [token] = useState(() => tokenFromHash(window.location.hash));
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [code, setCode] = useState('');
  const [useBackupCode, setUseBackupCode] = useState(false);
  const [errorNotice, setErrorNotice] = useState<AuthFailure>(NO_ERROR);
  const error = errorNotice.text;
  const setError = (text: string) => setErrorNotice({ text, retryInMinutes: null });
  const [isLoading, setIsLoading] = useState(false);

  // Токен не остаётся в адресной строке и истории браузера.
  useEffect(() => {
    if (window.location.hash) {
      window.history.replaceState(window.history.state, '', window.location.pathname);
    }
  }, []);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (isLoading || token === null) return;
    setError('');
    if (!meetsPasswordPolicy(newPassword)) {
      setError(tObj.auth.passwordRules);
      return;
    }
    if (newPassword !== confirmPassword) {
      setError(tObj.auth.passwordsDoNotMatch);
      return;
    }
    if (useBackupCode ? !/^[A-Za-z0-9]{4}-?[A-Za-z0-9]{4}$/.test(code) : !/^\d{6}$/.test(code)) {
      setError(useBackupCode ? tObj.auth.backupCodeFormat : tObj.auth.mfaCodeFormat);
      return;
    }
    setIsLoading(true);
    try {
      await confirmPasswordReset(token, newPassword, code);
      navigate('/login', { replace: true, state: { passwordReset: true } });
    } catch (err: unknown) {
      setIsLoading(false);
      setCode('');
      if (axios.isAxiosError(err) && !err.response) {
        setError(tObj.auth.networkError);
        return;
      }
      // Отказ сервера — переводом по коду (Р-145).
      setErrorNotice(readAuthFailure(err, tObj.auth.serverErrors) ?? { text: tObj.auth.resetFailed, retryInMinutes: null });
    }
  };

  const toggleBackupCode = () => {
    setUseBackupCode(current => !current);
    setCode('');
    setError('');
  };

  return (
    <Box
      sx={{
        minHeight: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        p: 3,
        backgroundImage: 'linear-gradient(135deg, #667eea 0%, #764ba2 100%)',
      }}
    >
      <Paper elevation={8} sx={{ width: '100%', maxWidth: 480, p: 5, borderRadius: 3 }}>
        <Box sx={{ textAlign: 'center', mb: 4 }}>
          <Box
            component="img"
            src={logoUrl}
            alt="MilliKart group"
            // Знак тёмно-синий и на тёмной теме теряется — подложка белая, как в шапке.
            sx={{ display: 'block', width: 180, height: 'auto', mx: 'auto', mb: 3, p: 1, boxSizing: 'content-box', borderRadius: 1, bgcolor: 'common.white' }}
          />
          <Typography variant="h5" sx={{ fontWeight: 700 }}>{tObj.auth.resetPageTitle}</Typography>
        </Box>

        {error && (
          <Alert severity="error" sx={{ mb: 3 }} onClose={() => setError('')}>
            {error}
            <LockedRetryIn minutes={errorNotice.retryInMinutes} />
          </Alert>
        )}

        {token === null ? (
          <Stack spacing={3}>
            <Alert severity="warning">{tObj.auth.resetLinkMissing}</Alert>
            <Button variant="contained" onClick={() => navigate('/login', { replace: true })}>
              {tObj.auth.backToSignIn}
            </Button>
          </Stack>
        ) : (
          <form onSubmit={handleSubmit} noValidate>
            <Stack spacing={3}>
              <Alert severity="info">{tObj.auth.resetPageIntro}</Alert>
              <TextField
                fullWidth
                label={tObj.auth.newPasswordLabel}
                name="new-password"
                type={showPassword ? 'text' : 'password'}
                autoComplete="new-password"
                autoFocus
                value={newPassword}
                onChange={(e) => setNewPassword(e.target.value)}
                disabled={isLoading}
                helperText={tObj.auth.passwordRules}
                InputProps={{
                  endAdornment: (
                    <InputAdornment position="end">
                      <IconButton onClick={() => setShowPassword(!showPassword)} edge="end" disabled={isLoading} tabIndex={-1}>
                        {showPassword ? <VisibilityOffIcon /> : <VisibilityIcon />}
                      </IconButton>
                    </InputAdornment>
                  )
                }}
              />
              <TextField
                fullWidth
                label={tObj.auth.confirmPasswordLabel}
                name="confirm-password"
                type={showPassword ? 'text' : 'password'}
                autoComplete="new-password"
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                disabled={isLoading}
              />
              {useBackupCode ? (
                <TextField
                  key="backup-code"
                  fullWidth
                  label={tObj.auth.backupCodeLabel}
                  name="backup-code"
                  autoComplete="off"
                  value={code}
                  onChange={(e) => setCode(e.target.value.toUpperCase().replace(/[^A-Z0-9-]/g, '').slice(0, 9))}
                  disabled={isLoading}
                  inputProps={{ maxLength: 9, style: { fontFamily: 'monospace' } }}
                />
              ) : (
                <TextField
                  key="app-code"
                  fullWidth
                  label={tObj.auth.mfaCodeLabel}
                  name="one-time-code"
                  autoComplete="one-time-code"
                  value={code}
                  onChange={(e) => setCode(e.target.value.replace(/\D/g, '').slice(0, 6))}
                  disabled={isLoading}
                  inputProps={{ inputMode: 'numeric', pattern: '[0-9]*', maxLength: 6 }}
                />
              )}
              <Button
                type="submit"
                variant="contained"
                size="large"
                fullWidth
                disabled={isLoading}
                sx={{ py: 1.75, fontWeight: 600, fontSize: '1rem' }}
              >
                {isLoading ? <CircularProgress size={24} sx={{ color: 'white' }} /> : tObj.auth.resetSubmit}
              </Button>
              <Button size="small" onClick={toggleBackupCode} disabled={isLoading}>
                {useBackupCode ? tObj.auth.useAppCode : tObj.auth.resetUseBackupCode}
              </Button>
              <Button onClick={() => navigate('/login', { replace: true })} disabled={isLoading}>
                {tObj.auth.backToSignIn}
              </Button>
            </Stack>
          </form>
        )}
      </Paper>
    </Box>
  );
};
