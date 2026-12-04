import React, { useEffect, useRef, useState } from 'react';
import axios from 'axios';
import { Alert, AlertTitle, Box, Button, InputAdornment, Paper, Stack, TextField, Tooltip, Typography } from '@mui/material';
import { Cancel as CancelIcon, DoneAll as CompleteIcon } from '@mui/icons-material';
import { apiClient } from '../api/client';
import { useLanguage } from '../context/LanguageContext';
import type { MoneyAction, TransactionActions } from '../types/transaction';
import { formatCurrency, formatDateTime } from '../utils/format';
import { readMoneyOperationFailure, type MoneyOperationFailure } from '../utils/moneyOperationError';
import { ConfirmDialog } from './ConfirmDialog';

interface MoneyActionsPanelProps {
  /** Кнопки решает сервер, своих правил здесь не заводить. */
  actions: TransactionActions;
  currency: string;
  /** Показываем в окне подтверждения, чтобы было видно, какую операцию проводят. */
  identifiers: { label: string; value: string }[];
  /** Адрес операции портала или заказа выписки; пути возврата, списания и итога от него одинаковы. */
  baseUrl: string;
  /** Перечитать данные с сервера и после успеха, и после отказа. */
  onChanged: () => Promise<void> | void;
  /** Пояснение над кнопками. */
  description?: React.ReactNode;
}

// Сумма в копейках: дробные числа ошибаются на сотых при сравнении.
const toCents = (value: number): number => Math.round(value * 100);
const toInput = (value: number | undefined): string => (value === undefined ? '' : value.toFixed(2));
// Больше нуля и не больше двух знаков, запятая как точка. Иначе null.
const parseAmount = (text: string): number | null => {
  const normalized = text.trim().replace(',', '.');
  return /^\d+(\.\d{1,2})?$/.test(normalized) ? Number(normalized) : null;
};

/** Возврат, списание и итог неподтверждённой операции. Проверка суммы здесь только подсказка, решает сервер. */
export const MoneyActionsPanel: React.FC<MoneyActionsPanelProps> = ({
  actions,
  currency,
  identifiers,
  baseUrl,
  onChanged,
  description,
}) => {
  const { tObj } = useLanguage();
  const d = tObj.transactions.detail;

  const [dialog, setDialog] = useState<'refund' | 'capture' | null>(null);
  const [amountText, setAmountText] = useState('');
  // Необязательная причина, только для журнала аудита; до 255 символов.
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState<'refund' | 'capture' | null>(null);
  // Отказ показываем в самом окне. После неизвестного исхода повторить отсюда нельзя.
  const [failure, setFailure] = useState<MoneyOperationFailure | null>(null);
  const [resolveTarget, setResolveTarget] = useState<boolean | null>(null);
  const [resolveBusy, setResolveBusy] = useState(false);
  const [resolveError, setResolveError] = useState<string | null>(null);

  // Отказ держим на виду, над полем суммы: внизу окна его не замечали.
  const failureRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (failure && dialog) {
      failureRef.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    }
  }, [failure, dialog]);

  const { refund, capture, unresolved } = actions;
  const outcomeUnknown = failure?.outcome === 'unknown';
  const reasonOf = (action: MoneyAction): string => (action.reason ? d.moneyReasons[action.reason] : d.moneyReasons.other);
  const kindOf = (kind: string | null): string =>
    kind === 'CAPTURE' ? d.unresolvedKindCapture : kind === 'REFUND' ? d.unresolvedKindRefund : '—';

  if (!refund && !capture && !unresolved) {
    return null;
  }

  const openDialog = (kind: 'refund' | 'capture') => {
    setAmountText(toInput((kind === 'refund' ? refund : capture)?.maxAmount));
    setDialog(kind);
  };

  // Сумма или причина, почему её нельзя отправить.
  const checkAmount = (action: MoneyAction | null | undefined): { amount: number | null; error: string | null } => {
    const amount = parseAmount(amountText);
    if (amount === null || toCents(amount) <= 0) {
      return { amount: null, error: d.amountInvalid };
    }
    if (action?.maxAmount !== undefined && toCents(amount) > toCents(action.maxAmount)) {
      return { amount: null, error: d.amountAboveMax };
    }
    return { amount, error: null };
  };
  const dialogAction = dialog === 'refund' ? refund : dialog === 'capture' ? capture : null;
  const amountCheck = checkAmount(dialogAction);
  // Остаток после частичной суммы: у возврата — сколько ещё можно вернуть, у списания — несписанный холд.
  const remainder = dialogAction?.maxAmount !== undefined && amountCheck.amount !== null
    ? (toCents(dialogAction.maxAmount) - toCents(amountCheck.amount)) / 100
    : 0;

  const run = async (kind: 'refund' | 'capture') => {
    const action = kind === 'refund' ? refund : capture;
    const { amount } = checkAmount(action);
    if (!action?.enabled || amount === null) return;
    setFailure(null);
    setBusy(true);
    try {
      const url = kind === 'refund' ? `${baseUrl}/refund` : `${baseUrl}/complete`;
      const body = kind === 'refund' && reason.trim() ? { amount, reason: reason.trim() } : { amount };
      await apiClient.post(url, body);
      setDone(kind);
      setDialog(null);
      setReason('');
    } catch (err: unknown) {
      setFailure(readMoneyOperationFailure(err, kind === 'refund' ? 'Refund failed' : 'Capture failed'));
    } finally {
      setBusy(false);
      await onChanged();
    }
  };

  const resolve = async () => {
    if (resolveTarget === null) return;
    setResolveBusy(true);
    setResolveError(null);
    try {
      await apiClient.post(`${baseUrl}/resolve-outcome`, { executed: resolveTarget });
      setFailure(null);
      setResolveTarget(null);
      await onChanged();
    } catch (err: unknown) {
      const serverMessage = axios.isAxiosError(err) ? err.response?.data?.message : undefined;
      setResolveError(typeof serverMessage === 'string' && serverMessage ? serverMessage : d.resolveFailed);
    } finally {
      setResolveBusy(false);
    }
  };

  const failureNotice = failure && (
    <Alert ref={failureRef} severity={outcomeUnknown ? 'warning' : 'error'} sx={{ mt: 2 }}>
      {outcomeUnknown && <AlertTitle sx={{ fontWeight: 700 }}>{d.unresolvedTitle}</AlertTitle>}
      {failure.message}
      {outcomeUnknown && ` ${d.unresolvedHint}`}
    </Alert>
  );

  const frame = (amountLabel: string, amount: number | null | undefined, remainderLabel?: string) => (
    <Box sx={{ mt: 2, p: 2, borderRadius: 1, border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover' }}>
      {identifiers.map(item => (
        <Typography key={item.label} variant="body2" sx={{ fontWeight: 600 }}>
          {item.label}: <Box component="span" sx={{ fontFamily: 'monospace' }}>{item.value}</Box>
        </Typography>
      ))}
      <Typography variant="body2">
        {amountLabel}: {amount === undefined || amount === null ? '—' : formatCurrency(amount, currency)}
      </Typography>
      {remainderLabel && remainder > 0 && (
        <Typography variant="body2">
          {remainderLabel}: {formatCurrency(remainder, currency)}
        </Typography>
      )}
    </Box>
  );

  const amountField = (action: MoneyAction | null | undefined, wholeLabel: string) => (
    <Box sx={{ mt: 2, display: 'flex', gap: 1, alignItems: 'flex-start' }}>
      <TextField
        label={d.amountLabel}
        value={amountText}
        onChange={event => setAmountText(event.target.value)}
        disabled={busy}
        error={amountCheck.error !== null}
        helperText={amountCheck.error
          ?? (action?.maxAmount !== undefined ? `${d.amountUpTo}: ${formatCurrency(action.maxAmount, currency)}` : ' ')}
        fullWidth
        slotProps={{
          input: { endAdornment: <InputAdornment position="end">{currency}</InputAdornment> },
          htmlInput: { inputMode: 'decimal' },
        }}
      />
      <Button
        onClick={() => setAmountText(toInput(action?.maxAmount))}
        disabled={busy}
        sx={{ mt: 1, whiteSpace: 'nowrap' }}
      >
        {wholeLabel}
      </Button>
    </Box>
  );

  // Выключенная кнопка не получает событий мыши, поэтому подсказка висит на обёртке.
  const button = (kind: 'refund' | 'capture', action: MoneyAction) => (
    <Tooltip title={action.enabled ? '' : reasonOf(action)}>
      <span>
        <Button
          variant="outlined"
          color={kind === 'refund' ? 'warning' : 'success'}
          startIcon={kind === 'refund' ? <CancelIcon /> : <CompleteIcon />}
          disabled={!action.enabled || outcomeUnknown}
          onClick={() => openDialog(kind)}
          sx={{ py: 1.5, px: 3 }}
        >
          {kind === 'refund' ? d.refundAction : d.completeAction}
        </Button>
      </span>
    </Tooltip>
  );

  return (
    <Paper elevation={2} sx={{ p: 3, mb: 3, bgcolor: 'background.paper', border: '1px solid', borderColor: 'divider' }}>
      <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 3, flexWrap: 'wrap' }}>
        <Box sx={{ flex: 1, minWidth: 260 }}>
          <Typography variant="h6" sx={{ mb: 1, fontWeight: 600, color: 'text.primary' }}>
            {d.actionsTitle}
          </Typography>
          {description}
          {refund?.enabled && refund.maxAmount !== undefined && (
            <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
              {d.refundableLeft}:{' '}
              <Box component="span" sx={{ fontWeight: 700, color: 'text.primary' }}>
                {formatCurrency(refund.maxAmount, currency)}
              </Box>
            </Typography>
          )}
          {done && (
            <Alert severity="success" sx={{ mt: 1.5 }} onClose={() => setDone(null)}>
              {done === 'refund' ? d.eventRefunded : d.eventCaptured}
            </Alert>
          )}
          {!dialog && failureNotice}
          {unresolved && (
            <Alert severity="warning" sx={{ mt: 1.5 }}>
              <AlertTitle sx={{ fontWeight: 700 }}>
                {unresolved.state === 'IN_PROGRESS' ? d.unresolvedInProgressTitle : d.unresolvedTitle}
              </AlertTitle>
              <Typography variant="body2" sx={{ fontWeight: 600 }}>
                {kindOf(unresolved.kind)}: {formatCurrency(unresolved.amount, currency)}
              </Typography>
              <Typography variant="body2">
                {d.unresolvedStartedAt}: {unresolved.startedAt ? formatDateTime(unresolved.startedAt) : '—'}
                {' · '}{d.unresolvedStartedBy}: {unresolved.startedBy || '—'}
              </Typography>
              <Typography variant="body2" sx={{ mt: 0.5 }}>
                {unresolved.state === 'IN_PROGRESS' ? d.unresolvedInProgressHint : d.unresolvedHint}
              </Typography>
              {unresolved.resolvable && (
                <Stack direction="row" spacing={1} sx={{ mt: 1.5 }}>
                  <Button size="small" variant="outlined" color="success" onClick={() => setResolveTarget(true)}>
                    {d.resolveExecuted}
                  </Button>
                  <Button size="small" variant="outlined" color="inherit" onClick={() => setResolveTarget(false)}>
                    {d.resolveNotExecuted}
                  </Button>
                </Stack>
              )}
            </Alert>
          )}
        </Box>
        <Stack direction="row" spacing={1.5}>
          {capture && button('capture', capture)}
          {refund && button('refund', refund)}
        </Stack>
      </Box>

      <ConfirmDialog
        open={dialog === 'capture'}
        title={d.completeTitle}
        question={d.captureExplains}
        confirmLabel={d.confirmCapture}
        confirmColor="success"
        confirmIcon={<CompleteIcon />}
        busy={busy}
        confirmDisabled={outcomeUnknown || !capture?.enabled || amountCheck.error !== null}
        onConfirm={() => run('capture')}
        onCancel={() => setDialog(null)}
      >
        {failureNotice}
        {amountField(capture, d.amountWholeCapture)}
        {frame(d.captureAmount, amountCheck.amount, d.captureReleased)}
        {remainder > 0 && <Alert severity="info" sx={{ mt: 2 }}>{d.capturePartialHint}</Alert>}
      </ConfirmDialog>

      <ConfirmDialog
        open={dialog === 'refund'}
        title={d.refundTitle}
        question={d.refundQuestion}
        cancelLabel={d.keepTransaction}
        confirmLabel={d.confirmRefund}
        busy={busy}
        confirmDisabled={outcomeUnknown || !refund?.enabled || amountCheck.error !== null}
        onConfirm={() => run('refund')}
        onCancel={() => setDialog(null)}
      >
        {failureNotice}
        {amountField(refund, d.amountWholeRefund)}
        {frame(d.refundAmount, amountCheck.amount, d.refundRemains)}
        <TextField
          label={d.refundReason}
          helperText={d.refundReasonHint}
          value={reason}
          onChange={event => setReason(event.target.value)}
          disabled={busy}
          fullWidth
          multiline
          minRows={2}
          slotProps={{ htmlInput: { maxLength: 255 } }}
          sx={{ mt: 2 }}
        />
      </ConfirmDialog>

      {/* В рамке — какую операцию отмечают: вид, сумма и кто отправил. */}
      <ConfirmDialog
        open={resolveTarget !== null && unresolved !== null}
        title={resolveTarget ? d.resolveExecutedTitle : d.resolveNotExecutedTitle}
        question={resolveTarget ? d.resolveExecutedQuestion : d.resolveNotExecutedQuestion}
        confirmLabel={resolveTarget ? d.resolveExecuted : d.resolveNotExecuted}
        confirmColor={resolveTarget ? 'success' : 'warning'}
        busy={resolveBusy}
        onConfirm={resolve}
        onCancel={() => { setResolveTarget(null); setResolveError(null); }}
      >
        {unresolved && frame(kindOf(unresolved.kind), unresolved.amount)}
        {unresolved && (
          <Typography variant="body2" sx={{ mt: 1 }}>
            {d.unresolvedStartedBy}: {unresolved.startedBy || '—'}
          </Typography>
        )}
        {resolveError && <Alert severity="error" sx={{ mt: 2 }}>{resolveError}</Alert>}
      </ConfirmDialog>
    </Paper>
  );
};
