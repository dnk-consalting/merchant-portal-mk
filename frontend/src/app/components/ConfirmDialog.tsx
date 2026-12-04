import React from 'react';
import {
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
} from '@mui/material';
import { useLanguage } from '../context/LanguageContext';

interface ConfirmDialogProps {
  open: boolean;
  title: React.ReactNode;
  question: React.ReactNode;
  children?: React.ReactNode;
  confirmLabel: React.ReactNode;
  confirmColor?: 'error' | 'warning' | 'success' | 'primary';
  confirmIcon?: React.ReactNode;
  cancelLabel?: React.ReactNode;
  /** Запрос идёт: обе кнопки погашены, окно не закрыть. */
  busy?: boolean;
  /**
   * Гасит только подтверждение: пока исход денежной операции неизвестен, повторять её нельзя, а закрыть окно
   * можно.
   */
  confirmDisabled?: boolean;
  maxWidth?: 'xs' | 'sm';
  onConfirm: () => void;
  onCancel: () => void;
}

/**
 * Единственное окно подтверждения, второе не заводить. На время запроса обе кнопки гаснут, чтобы двойной клик не
 * отправил два запроса.
 */
export const ConfirmDialog: React.FC<ConfirmDialogProps> = ({
  open,
  title,
  question,
  children,
  confirmLabel,
  confirmColor = 'error',
  confirmIcon,
  cancelLabel,
  busy = false,
  confirmDisabled = false,
  maxWidth = 'sm',
  onConfirm,
  onCancel,
}) => {
  const { tObj } = useLanguage();

  return (
    <Dialog
      open={open}
      // Пока идёт запрос, окно не закрыть кликом мимо.
      onClose={() => { if (!busy) onCancel(); }}
      maxWidth={maxWidth}
      fullWidth
    >
      <DialogTitle sx={{ fontWeight: 700 }}>{title}</DialogTitle>
      <DialogContent>
        <DialogContentText>{question}</DialogContentText>
        {children}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2.5, gap: 1 }}>
        {/* Фокус на безопасной кнопке, чтобы случайный Enter ничего не подтвердил. */}
        <Button onClick={onCancel} variant="outlined" disabled={busy} autoFocus>
          {cancelLabel ?? tObj.common.cancel}
        </Button>
        <Button
          onClick={onConfirm}
          variant="contained"
          color={confirmColor}
          startIcon={confirmIcon}
          disabled={busy || confirmDisabled}
        >
          {confirmLabel}
        </Button>
      </DialogActions>
    </Dialog>
  );
};
