import React, { useState, useEffect, useCallback } from 'react';
import { useParams, useNavigate, useLocation } from 'react-router';
import axios from 'axios';
import { apiClient } from '../api/client';
import {
  Box,
  CircularProgress,
  Paper,
  Typography,
  Button,
  IconButton,
  Chip,
  Stack,
  Divider,
  Dialog,
  DialogTitle,
  DialogContent,
  DialogActions,
  Grid,
  Tooltip,
  Alert,
  Snackbar,
  LinearProgress,
  Avatar,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
} from '@mui/material';
import {
  ArrowBack as BackIcon,
  ContentCopy as CopyIcon,
  Share as ShareIcon,
  Cancel as CancelIcon,
  CheckCircle as CheckCircleIcon,
  ErrorOutline as ExpiredIcon,
  Email as EmailIcon,
  WhatsApp as WhatsAppIcon,
  QrCode as QrCodeIcon,
  Person as PersonIcon,
  Link as LinkIcon,
  Schedule as TimeIcon,
  Replay as RepeatIcon,
  OpenInNew as OpenIcon,
  Receipt as ReceiptIcon,
  Loop as UsageIcon,
  Done as DoneIcon,
  Warning as WarningIcon,
  Restore as RestoreIcon,
} from '@mui/icons-material';
import {
  formatDateTime,
  formatTimeLeft,
  expiryPercent,
  getLinkStatusColors,
  mailtoHref,
  parseLinkStatus,
  parseLinkUsageType,
  parsePaymentType,
  whatsAppHref,
} from '../utils/payByLinkData';
import { formatCurrency } from '../utils/format';
import { parseTransactionStatus } from '../types/transaction';
import { getStatusColorScheme } from '../utils/statusColors';
import { statusLabel } from '../i18n/translations';
import type { PaymentLink } from '../utils/payByLinkData';
import type { TerminalOptionDto } from '../types/dto';
import { buildTerminalIndex, terminalLabel, terminalSubLabel } from '../utils/terminals';
import { linkStatusLabel } from '../i18n/translations';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { LinkQrCode } from '../components/LinkQrCode';
import { useAuth } from '../context/AuthContext';
import { canWriteLinks } from '../auth/actionAccess';

const InfoRow: React.FC<{ label: string; value: React.ReactNode; mono?: boolean }> = ({ label, value, mono }) => (
  <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', py: 1.25, gap: 2 }}>
    <Typography variant="body2" color="text.secondary" sx={{ flexShrink: 0, minWidth: 140 }}>
      {label}
    </Typography>
    <Box sx={{ textAlign: 'right', flex: 1 }}>
      {typeof value === 'string' ? (
        <Typography variant="body2" sx={{ fontWeight: 600, fontFamily: mono ? 'monospace' : 'inherit', wordBreak: 'break-all' }}>
          {value}
        </Typography>
      ) : value}
    </Box>
  </Box>
);

interface TimelineEvent {
  label: string;
  time: string;
  icon: React.ReactNode;
  color: string;
  detail?: string;
}

const buildTimeline = (link: PaymentLink): TimelineEvent[] => {
  const events: TimelineEvent[] = [
    {
      label: 'Link Created',
      time: formatDateTime(link.createdAt),
      icon: <LinkIcon sx={{ fontSize: 16 }} />,
      color: '#1565c0',
      detail: `Expiry set to ${formatDateTime(link.expiresAt)}`,
    },
  ];

  // По дате оплаты, а не по статусу: статуса `paid` у бэкенда нет (Р-33).
  if (link.paidAt) {
    // Карту API по ссылке не отдаёт — она в операции; подставлять `Visa ···· 4242` нельзя (Р-48).
    events.push({
      label: 'Payment Received',
      time: formatDateTime(link.paidAt),
      icon: <CheckCircleIcon sx={{ fontSize: 16 }} />,
      color: '#2e7d32',
      detail: formatCurrency(link.amount, link.currency),
    });
    // «Customer Redirected» не показывается: времени у события в API нет, выдумывать нельзя (Р-48).
  }

  if (link.status === 'EXPIRED') {
    events.push({
      label: 'Link Expired',
      time: formatDateTime(link.expiresAt),
      icon: <ExpiredIcon sx={{ fontSize: 16 }} />,
      color: '#546e7a',
      detail: 'No payment was received before expiry',
    });
  }

  if (link.status === 'CANCELED') {
    events.push({
      label: 'Link Cancelled',
      // Момента отмены бэкенд не отдаёт, выдумывать его нельзя (Р-48).
      time: '—',
      icon: <CancelIcon sx={{ fontSize: 16 }} />,
      color: '#c62828',
      detail: 'Manually cancelled by merchant',
    });
  }

  return events;
};

// Только ответ `GET /payment-links/{id}/transactions`: сочинять операции по полям ссылки нельзя (Р-48).
const LinkedTransactions: React.FC<{ link: PaymentLink }> = ({ link }) => {
  const navigate = useNavigate();
  const { tObj } = useLanguage();
  const [transactions, setTransactions] = useState<any[]>([]);
  // Отказ загрузки — отдельно от «платежей ещё нет»: 403 или 500 не значит, что никто не платил.
  const [loadFailed, setLoadFailed] = useState(false);

  useEffect(() => {
    if (!link.id) return;
    const controller = new AbortController();
    setLoadFailed(false);
    apiClient.get(`/api/v1/payment-links/${link.id}/transactions`, { signal: controller.signal })
      .then(res => {
        setTransactions(Array.isArray(res.data) ? res.data : []);
      })
      .catch(err => {
        if (axios.isCancel(err)) return;
        setTransactions([]);
        setLoadFailed(true);
      });
    return () => controller.abort();
  }, [link.id]);

  const displayTxns = transactions;

  return (
    <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, overflow: 'hidden' }}>
      <Box sx={{ px: 3, py: 2, display: 'flex', alignItems: 'center', gap: 1, borderBottom: '1px solid', borderColor: 'divider' }}>
        <ReceiptIcon color="action" fontSize="small" />
        <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>
          Linked Transactions
        </Typography>
        <Chip label={displayTxns.length} size="small" sx={{ ml: 0.5, height: 18, fontSize: '0.7rem' }} />
      </Box>

      {loadFailed ? (
        <Alert severity="error" sx={{ m: 2 }}>{tObj.common.loadFailed}</Alert>
      ) : displayTxns.length === 0 ? (
        <Box sx={{ py: 5, textAlign: 'center' }}>
          <ReceiptIcon sx={{ fontSize: 40, color: 'text.disabled', mb: 1 }} />
          <Typography variant="body2" color="text.secondary">
            No transactions yet — they will appear once the customer opens or pays.
          </Typography>
        </Box>
      ) : (
        <TableContainer>
          <Table size="small">
            <TableHead>
              <TableRow sx={{ bgcolor: 'action.hover' }}>
                <TableCell sx={{ fontWeight: 600 }}>{tObj.transactions.columns.providerOrderId}</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>{tObj.transactions.columns.ridByMerchant}</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>Date & Time</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>Payer IP</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>Device / User-Agent</TableCell>
                <TableCell sx={{ fontWeight: 600 }} align="right">Amount</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>Status</TableCell>
                <TableCell sx={{ fontWeight: 600 }}>{tObj.transactions.columns.id}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {displayTxns.map((txn: any) => {
                // Незнакомый статус — серый и как есть, а не «PENDING» по умолчанию (P2-12).
                const status = parseTransactionStatus(txn.status);
                const statusRaw = txn.status === null || txn.status === undefined ? undefined : String(txn.status);
                const scheme = getStatusColorScheme(status);

                return (
                  <TableRow
                    key={txn.id}
                    hover
                    // Без router state: карточка операции грузит себя сама (P3-7).
                    onClick={() => navigate(`/transactions/${txn.id}`)}
                    sx={{ cursor: 'pointer', '&:hover': { bgcolor: 'action.hover' } }}
                  >
                    <TableCell>
                      <Typography variant="caption" sx={{ fontFamily: 'monospace', fontWeight: 700 }}>
                        {txn.providerOrderId || '—'}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography variant="caption" sx={{ fontFamily: 'monospace', fontWeight: 700 }}>
                        {txn.ridByMerchant || '—'}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography variant="caption" color="text.secondary">
                        {txn.createdAt ? formatDateTime(new Date(txn.createdAt)) : '—'}
                      </Typography>
                    </TableCell>
                    {/* Адрес и устройство плательщика бывают пусты — «не записано», ничего не подставлять (Р-48). */}
                    <TableCell>
                      <Typography variant="caption" sx={{ fontFamily: 'monospace', fontWeight: 600 }}>
                        {txn.clientIp || '—'}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography variant="caption" color="text.secondary" sx={{ maxWidth: 180, display: 'block', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {txn.userAgent || '—'}
                      </Typography>
                    </TableCell>
                    <TableCell align="right">
                      <Typography variant="caption" sx={{ fontWeight: 700 }}>
                        {formatCurrency(Number(txn.amount), txn.currency || link.currency)}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Chip
                        label={statusLabel(tObj, status, statusRaw)}
                        size="small"
                        variant="outlined"
                        sx={{ fontWeight: 700, fontSize: '0.68rem', bgcolor: scheme.light, color: scheme.contrastText }}
                      />
                    </TableCell>
                    <TableCell>
                      <Typography
                        variant="caption"
                        color="text.secondary"
                        sx={{ fontFamily: 'monospace', fontSize: '0.68rem' }}
                      >
                        {txn.id}
                      </Typography>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </Paper>
  );
};

import { useLanguage } from '../context/LanguageContext';

export const PayByLinkDetailPage: React.FC = () => {
  const navigate = useNavigate();
  const { id } = useParams<{ id: string }>();
  const location = useLocation();
  const { tObj } = useLanguage();
  const stateLink = location.state?.link as PaymentLink | undefined;

  const [link, setLink] = useState<PaymentLink | null>(stateLink || null);
  // «Не найдена» показывается только после ответа сервера. Пока запрос идёт — загрузка; при
  // отказе (403, 500, сеть) — его текст, а не «ссылка не найдена».
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'failed'>('loading');
  const [loadError, setLoadError] = useState<string | null>(null);
  // Терминалы берутся все, включая заблокированные: ссылка, созданная на снятом с обслуживания
  // терминале, должна сохранить его подпись.
  const [terminalIndex, setTerminalIndex] = useState<Record<number, TerminalOptionDto>>({});

  useEffect(() => {
    const controller = new AbortController();
    apiClient.get('/api/v1/terminals/options', { signal: controller.signal })
      .then(res => setTerminalIndex(buildTerminalIndex(res.data)))
      .catch(() => {});
    return () => controller.abort();
  }, []);

  const fetchLink = useCallback((signal?: AbortSignal) => {
    if (!id) return;
    apiClient.get(`/api/v1/payment-links/${id}`, { signal })
      .then(res => {
        const l = res.data;
        if (l && l.id) {
          setLink({
            id: l.id,
            shortCode: l.id.slice(0, 8).toUpperCase(),
            url: `${window.location.origin}/api/v1/payment-links/${l.id}/open`,
            status: parseLinkStatus(l.status),
            statusRaw: l.status === null || l.status === undefined ? undefined : String(l.status),
            amount: l.amount,
            currency: l.currency || 'AZN',
            description: l.description || '',
            // Пусто — не указано (Р-48): заглушка вроде «N/A» зажгла бы кнопки письма и WhatsApp.
            customerName: l.customer?.fullName || l.customerName || '',
            customerEmail: l.customer?.email || l.customerEmail || '',
            customerPhone: l.customer?.phone || l.customerPhone || '',
            usageType: parseLinkUsageType(l.usageType),
            maxUses: l.maxPayments || 1,
            usedCount: l.currentPaymentsCount || 0,
            // Сколько платежей возвращено (Р-50); usedCount возврат не уменьшает.
            refundedCount: l.refundedPaymentsCount || 0,
            createdAt: new Date(l.createdAt),
            expiresAt: l.expiresAt ? new Date(l.expiresAt) : new Date(Date.now() + 86400000),
            paymentType: parsePaymentType(l.paymentType),
            // Последний успешный платёж (P2-15), как в списке; пусто — платежей не было.
            paidAt: l.lastPaidAt ? new Date(l.lastPaidAt) : undefined,
            terminalId: typeof l.terminal === 'number' ? l.terminal : undefined,
          });
        }
        setLoadState('ready');
        setLoadError(null);
      })
      .catch(err => {
        if (axios.isCancel(err)) return;
        setLoadState('failed');
        setLoadError(axios.isAxiosError(err) ? (err.response?.data?.message ?? null) : null);
      });
  }, [id]);

  useEffect(() => {
    const controller = new AbortController();
    fetchLink(controller.signal);
    return () => controller.abort();
  }, [fetchLink]);

  const [snackbar, setSnackbar] = useState<{ text: string; error?: boolean } | null>(null);
  const [cancelDialogOpen, setCancelDialogOpen] = useState(false);
  const [qrOpen, setQrOpen] = useState(false);
  const [cancelBusy, setCancelBusy] = useState(false);
  const [restoreDialogOpen, setRestoreDialogOpen] = useState(false);
  const [restoreBusy, setRestoreBusy] = useState(false);
  const { user } = useAuth();
  const canWrite = canWriteLinks(user?.role);
  if (!link) {
    return (
      <Box sx={{ textAlign: 'center', py: 10 }}>
        {loadState === 'loading' ? (
          <CircularProgress />
        ) : (
          <>
            <Typography variant="h6" color="text.secondary">
              {loadState === 'failed' ? (loadError ?? tObj.common.loadFailed) : tObj.errors.notFoundTitle}
            </Typography>
            <Button sx={{ mt: 2 }} onClick={() => navigate('/pay-by-link')}>{tObj.payByLinkDetail.backToLinks}</Button>
          </>
        )}
      </Box>
    );
  }

  const statusColors = getLinkStatusColors(link.status);
  const statusText = linkStatusLabel(tObj, link.status, link.statusRaw);
  const timeline = buildTimeline(link);
  const expPct = link.status === 'ACTIVE' ? expiryPercent(link) : null;
  const isActive = link.status === 'ACTIVE';

  const copy = (text: string, msg = 'Copied to clipboard') => {
    navigator.clipboard.writeText(text).catch(() => {});
    setSnackbar({ text: msg });
  };

  // Локальной правки нет (Р-34): карточка перечитывается и после успеха, и после отказа —
  // «отменена» на экране значит «отменена на бэкенде».
  const handleCancel = async () => {
    if (!link) return;
    setCancelBusy(true);
    try {
      await apiClient.patch(`/api/v1/payment-links/${link.id}`, { status: 'CANCELED' });
      setSnackbar({ text: tObj.payByLink.linkCancelledSuccess, error: false });
    } catch (err: any) {
      setSnackbar({
        text: err.response?.data?.message || err.response?.data?.error || tObj.payByLink.linkCancelFailed,
        error: true,
      });
    } finally {
      // Окно закрывается и после отказа — текст отказа виден в snackbar.
      setCancelBusy(false);
      setCancelDialogOpen(false);
      fetchLink();
    }
  };

  // ПС-06: сервер разрешает CANCELED → ACTIVE, пока срок не истёк; просроченную отменённую ссылку
  // восстанавливать нечем — для неё «создать такую же». Как отмена: перечитываем карточку при любом исходе.
  const canRestore = link.status === 'CANCELED' && link.expiresAt.getTime() > Date.now();
  const handleRestore = async () => {
    if (!link) return;
    setRestoreBusy(true);
    try {
      await apiClient.patch(`/api/v1/payment-links/${link.id}`, { status: 'ACTIVE' });
      setSnackbar({ text: tObj.payByLinkDetail.linkRestoredSuccess, error: false });
    } catch (err: any) {
      setSnackbar({
        text: err.response?.data?.message || err.response?.data?.error || tObj.payByLinkDetail.linkRestoreFailed,
        error: true,
      });
    } finally {
      setRestoreBusy(false);
      setRestoreDialogOpen(false);
      fetchLink();
    }
  };

  return (
    <Box>
      <Box sx={{ mb: 3.5, display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', flexWrap: 'wrap', gap: 2 }}>
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
          <IconButton onClick={() => navigate('/pay-by-link')} size="small" sx={{ border: '1px solid', borderColor: 'divider' }}>
            <BackIcon fontSize="small" />
          </IconButton>
          <Box>
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5, flexWrap: 'wrap' }}>
              <Typography variant="h5" sx={{ fontWeight: 700 }}>
                {link.shortCode}
              </Typography>
              <Chip
                label={statusText}
                size="small"
                sx={{ fontWeight: 700, bgcolor: statusColors.bgColor, color: statusColors.textColor, fontSize: '0.75rem' }}
              />
            </Box>
            <Typography variant="body2" color="text.secondary" sx={{ mt: 0.25 }}>
              {link.description}
            </Typography>
          </Box>
        </Box>

        <Stack direction="row" spacing={1.5} flexWrap="wrap">
          <Tooltip title="Copy payment link">
            <span>
              <Button
                variant="outlined"
                startIcon={<CopyIcon />}
                onClick={() => copy(link.url)}
                disabled={!isActive}
              >
                Copy Link
              </Button>
            </span>
          </Tooltip>
          <Tooltip title="Share">
            <span>
              <Button
                variant="outlined"
                startIcon={<ShareIcon />}
                disabled={!isActive}
                onClick={() => {
                  window.open(whatsAppHref(link, tObj.payByLink.messageText), '_blank', 'noopener');
                }}
              >
                Share
              </Button>
            </span>
          </Tooltip>
          <Button
            variant="outlined"
            startIcon={<QrCodeIcon />}
            disabled={!isActive}
            onClick={() => setQrOpen(true)}
          >
            {tObj.payByLink.qrCode}
          </Button>
          {isActive && canWrite && (
            <Button
              variant="outlined"
              color="error"
              startIcon={<CancelIcon />}
              onClick={() => setCancelDialogOpen(true)}
            >
              {tObj.payByLinkDetail.cancelLink}
            </Button>
          )}
          {canRestore && canWrite && (
            <Button
              variant="outlined"
              startIcon={<RestoreIcon />}
              onClick={() => setRestoreDialogOpen(true)}
            >
              {tObj.payByLinkDetail.restoreLink}
            </Button>
          )}
        </Stack>
      </Box>

      <Grid container spacing={3}>

        <Grid size={{ xs: 12, lg: 8 }}>
          <Stack spacing={3}>

            <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, overflow: 'hidden' }}>
              <Box sx={{
                px: 3, py: 2.5,
                background: link.status === 'COMPLETED'
                  ? 'linear-gradient(135deg, #1b5e20 0%, #2e7d32 100%)'
                  : link.status === 'ACTIVE'
                  ? 'linear-gradient(135deg, #0d47a1 0%, #1976d2 100%)'
                  : 'linear-gradient(135deg, #37474f 0%, #546e7a 100%)',
                color: 'white',
                display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 2,
              }}>
                <Box>
                  <Typography variant="caption" sx={{ opacity: 0.8, textTransform: 'uppercase', letterSpacing: 1, fontSize: '0.7rem' }}>
                    {link.status === 'COMPLETED' ? 'Amount Received' : 'Amount Requested'}
                  </Typography>
                  <Typography variant="h3" sx={{ fontWeight: 800, mt: 0.25, lineHeight: 1 }}>
                    {formatCurrency(link.amount, link.currency)}
                  </Typography>
                  <Typography variant="body2" sx={{ opacity: 0.85, mt: 0.75 }}>{link.description}</Typography>
                </Box>
                <Box sx={{ textAlign: 'right' }}>
                  {link.paidAt && (
                    <Box>
                      <Typography variant="caption" sx={{ opacity: 0.8 }}>Paid on</Typography>
                      <Typography variant="body1" sx={{ fontWeight: 700 }}>{formatDateTime(link.paidAt)}</Typography>
                    </Box>
                  )}
                  {link.status === 'ACTIVE' && (
                    <Box>
                      <Typography variant="caption" sx={{ opacity: 0.8 }}>Expires</Typography>
                      <Typography variant="body1" sx={{ fontWeight: 700 }}>{formatTimeLeft(link.expiresAt)}</Typography>
                      {expPct !== null && (
                        <LinearProgress
                          variant="determinate"
                          value={expPct}
                          sx={{ mt: 1, height: 4, borderRadius: 2, bgcolor: 'rgba(255,255,255,0.2)', '& .MuiLinearProgress-bar': { bgcolor: expPct < 20 ? '#ff5252' : expPct < 50 ? '#ffca28' : 'white' } }}
                        />
                      )}
                    </Box>
                  )}
                  {link.status === 'EXPIRED' && (
                    <Typography variant="body2" sx={{ opacity: 0.8 }}>Expired {formatDateTime(link.expiresAt)}</Typography>
                  )}
                  {link.status === 'CANCELED' && (
                    <Typography variant="body2" sx={{ opacity: 0.8 }}>Manually cancelled</Typography>
                  )}
                </Box>
              </Box>

              <Box sx={{ px: 3, py: 1.75, display: 'flex', alignItems: 'center', gap: 1.5, bgcolor: 'action.hover', borderTop: '1px solid', borderColor: 'divider' }}>
                <LinkIcon color="action" fontSize="small" />
                <Typography
                  variant="body2"
                  sx={{ flex: 1, fontFamily: 'monospace', fontWeight: 600, color: isActive ? 'primary.main' : 'text.secondary', wordBreak: 'break-all' }}
                >
                  {link.url}
                </Typography>
                <Tooltip title="Copy link">
                  <span>
                    <IconButton size="small" onClick={() => copy(link.url)} disabled={!isActive}>
                      <CopyIcon fontSize="small" />
                    </IconButton>
                  </span>
                </Tooltip>
                <Tooltip title="Open in new tab">
                  <span>
                    <IconButton size="small" disabled={!isActive} onClick={() => window.open(link.url, '_blank')}>
                      <OpenIcon fontSize="small" />
                    </IconButton>
                  </span>
                </Tooltip>
              </Box>
            </Paper>

            {link.paidAt && (
              <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 2 }}>
                  <ReceiptIcon color="action" fontSize="small" />
                  <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>Payment Details</Typography>
                </Box>
                <Divider sx={{ mb: 2 }} />
                <InfoRow
                  label="Payment Type"
                  value={
                    <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, justifyContent: 'flex-end' }}>
                      <Chip
                        label={link.paymentType ?? '—'}
                        size="small"
                        variant="outlined"
                        color={link.paymentType === 'DMS' ? 'warning' : link.paymentType === 'SMS' ? 'primary' : 'default'}
                        sx={{ fontWeight: 700, fontFamily: 'monospace' }}
                      />
                      <Typography variant="caption" color="text.secondary">
                        {link.paymentType === 'DMS' ? 'Authorize & Capture' : link.paymentType === 'SMS' ? 'Immediate charge' : '—'}
                      </Typography>
                    </Box>
                  }
                />
                {/* Стадии DMS, номера операции, карты и IP плательщика API по ссылке не отдаёт (Р-48): они — в
                    таблице операций ниже, списание холда — с карточки операции. */}
                <Divider sx={{ opacity: 0.5 }} />
                <InfoRow label="Paid At" value={formatDateTime(link.paidAt)} />
                <Divider sx={{ opacity: 0.5 }} />
                <InfoRow label="Amount" value={formatCurrency(link.amount, link.currency)} />
              </Paper>
            )}

            <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 2 }}>
                <UsageIcon color="action" fontSize="small" />
                <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>Link Settings</Typography>
              </Box>
              <Divider sx={{ mb: 2 }} />
              <InfoRow
                label={tObj.payByLinkDetail.summary.terminal}
                value={
                  <Box sx={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end' }}>
                    <Typography variant="body2" sx={{ fontFamily: 'monospace', fontWeight: 700 }}>
                      {terminalLabel({
                        terminalRid: terminalIndex[link.terminalId as number]?.terminalRid,
                        terminalLogin: terminalIndex[link.terminalId as number]?.login,
                        terminalName: terminalIndex[link.terminalId as number]?.name,
                        terminalId: link.terminalId
                      })}
                    </Typography>
                    {terminalSubLabel({
                      terminalRid: terminalIndex[link.terminalId as number]?.terminalRid,
                      terminalLogin: terminalIndex[link.terminalId as number]?.login,
                      terminalName: terminalIndex[link.terminalId as number]?.name
                    }) && (
                      <Typography variant="caption" color="text.secondary">
                        {terminalIndex[link.terminalId as number]?.name}
                      </Typography>
                    )}
                  </Box>
                }
              />
              <Divider sx={{ opacity: 0.5 }} />
              <InfoRow
                label="Payment Type"
                value={
                  <Chip
                    size="small"
                    label={link.paymentType === 'DMS' ? 'DMS — Authorize & Capture' : link.paymentType === 'SMS' ? 'SMS — Immediate Charge' : '—'}
                    color={link.paymentType === 'DMS' ? 'warning' : link.paymentType === 'SMS' ? 'primary' : 'default'}
                    variant="outlined"
                    sx={{ fontWeight: 600 }}
                  />
                }
              />
              <Divider sx={{ opacity: 0.5 }} />
              <InfoRow label="Usage Type" value={
                <Chip
                  size="small"
                  label={link.usageType === 'SINGLE' ? 'Single Use' : link.usageType === 'MULTIPLE' ? 'Multiple Uses' : '—'}
                  variant="outlined"
                  sx={{ fontWeight: 600 }}
                />
              } />
              {link.usageType === 'MULTIPLE' && (
                <>
                  <Divider sx={{ opacity: 0.5 }} />
                  <InfoRow
                    label="Usage"
                    value={
                      <Box sx={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 0.5 }}>
                        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5, justifyContent: 'flex-end' }}>
                          <Typography variant="body2" sx={{ fontWeight: 600 }}>{link.usedCount} / {link.maxUses}</Typography>
                          <LinearProgress
                            variant="determinate"
                            value={(link.usedCount / link.maxUses) * 100}
                            sx={{ width: 80, height: 6, borderRadius: 3 }}
                          />
                        </Box>
                        {/* Возврат не отменяет использование (Р-49): возвращённые — отдельной строкой (Р-50). */}
                        {link.refundedCount > 0 && (
                          <Typography variant="caption" color="text.secondary">
                            {tObj.payByLinkDetail.summary.refundedOfUsed}: {link.refundedCount}
                          </Typography>
                        )}
                      </Box>
                    }
                  />
                </>
              )}
              <Divider sx={{ opacity: 0.5 }} />
              <InfoRow label="Created" value={formatDateTime(link.createdAt)} />
              <Divider sx={{ opacity: 0.5 }} />
              <InfoRow label="Expires" value={formatDateTime(link.expiresAt)} />
            </Paper>

            <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 2.5 }}>
                <TimeIcon color="action" fontSize="small" />
                <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>Activity Timeline</Typography>
              </Box>
              <Box sx={{ position: 'relative', pl: 3 }}>
                <Box sx={{
                  position: 'absolute', left: 11, top: 12, bottom: 12,
                  width: 2, bgcolor: 'divider', borderRadius: 1,
                }} />

                {timeline.map((event, idx) => (
                  <Box key={idx} sx={{ display: 'flex', gap: 2, mb: idx < timeline.length - 1 ? 3 : 0, position: 'relative' }}>
                    <Box sx={{
                      width: 24, height: 24, borderRadius: '50%', flexShrink: 0,
                      bgcolor: event.color, display: 'flex', alignItems: 'center',
                      justifyContent: 'center', color: 'white', zIndex: 1,
                      boxShadow: `0 0 0 3px white, 0 0 0 4px ${event.color}33`,
                    }}>
                      {event.icon}
                    </Box>
                    <Box sx={{ flex: 1, pt: 0.25 }}>
                      <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 1.5, flexWrap: 'wrap' }}>
                        <Typography variant="body2" sx={{ fontWeight: 700 }}>{event.label}</Typography>
                        <Typography variant="caption" color="text.disabled">{event.time}</Typography>
                      </Box>
                      {event.detail && (
                        <Typography variant="caption" color="text.secondary" sx={{ display: 'block', mt: 0.25 }}>
                          {event.detail}
                        </Typography>
                      )}
                    </Box>
                  </Box>
                ))}
              </Box>
            </Paper>

            <LinkedTransactions link={link} />

          </Stack>
        </Grid>

        <Grid size={{ xs: 12, lg: 4 }}>
          <Stack spacing={3}>

            <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 2 }}>
                <PersonIcon color="action" fontSize="small" />
                <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>Customer</Typography>
              </Box>
              <Divider sx={{ mb: 2 }} />

              {link.customerName ? (
                <>
                  <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, mb: 2.5 }}>
                    <Avatar sx={{ width: 48, height: 48, bgcolor: 'primary.main', fontWeight: 700 }}>
                      {link.customerName.split(' ').map(n => n[0]).join('').slice(0, 2).toUpperCase()}
                    </Avatar>
                    <Box>
                      <Typography variant="body1" sx={{ fontWeight: 700 }}>{link.customerName}</Typography>
                      <Typography variant="caption" color="text.secondary">{link.customerEmail}</Typography>
                    </Box>
                  </Box>

                  {link.customerEmail && (
                    <>
                      <InfoRow label="Email" value={link.customerEmail} />
                      <Divider sx={{ opacity: 0.5 }} />
                    </>
                  )}
                  {link.customerPhone && (
                    <InfoRow label="Phone" value={link.customerPhone} mono />
                  )}

                  {isActive && (
                    <>
                      <Divider sx={{ my: 2 }} />
                      <Stack spacing={1}>
                        <Button
                          fullWidth
                          variant="outlined"
                          size="small"
                          startIcon={<EmailIcon />}
                          href={mailtoHref(link, tObj.payByLink.emailSubject, tObj.payByLink.messageText)}
                          disabled={!link.customerEmail}
                        >
                          Send by Email
                        </Button>
                        <Button
                          fullWidth
                          variant="outlined"
                          size="small"
                          color="success"
                          startIcon={<WhatsAppIcon />}
                          href={whatsAppHref(link, tObj.payByLink.messageText)}
                          target="_blank"
                          rel="noopener"
                          disabled={!link.customerPhone}
                        >
                          Send via WhatsApp
                        </Button>
                        <Button
                          fullWidth
                          variant="outlined"
                          size="small"
                          startIcon={<CopyIcon />}
                          onClick={() => copy(link.url)}
                        >
                          Copy Link
                        </Button>
                      </Stack>
                    </>
                  )}
                </>
              ) : (
                <Typography variant="body2" color="text.disabled" sx={{ fontStyle: 'italic', textAlign: 'center', py: 2 }}>
                  No customer info provided
                </Typography>
              )}
            </Paper>

            <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 2 }}>
                <TimeIcon color="action" fontSize="small" />
                <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem' }}>Status</Typography>
              </Box>
              <Divider sx={{ mb: 2 }} />

              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5, mb: 2 }}>
                <Box sx={{ width: 10, height: 10, borderRadius: '50%', bgcolor: statusColors.textColor, flexShrink: 0 }} />
                <Typography variant="body1" sx={{ fontWeight: 700, color: statusColors.textColor }}>{statusText}</Typography>
              </Box>

              {link.status === 'ACTIVE' && expPct !== null && (
                <Box>
                  <Box sx={{ display: 'flex', justifyContent: 'space-between', mb: 0.75 }}>
                    <Typography variant="caption" color="text.secondary">Time remaining</Typography>
                    <Typography variant="caption" sx={{ fontWeight: 700, color: expPct < 20 ? 'error.main' : 'text.primary' }}>
                      {formatTimeLeft(link.expiresAt)}
                    </Typography>
                  </Box>
                  <LinearProgress
                    variant="determinate"
                    value={expPct}
                    color={expPct < 20 ? 'error' : expPct < 50 ? 'warning' : 'primary'}
                    sx={{ height: 8, borderRadius: 4, mb: 1 }}
                  />
                  <Typography variant="caption" color="text.disabled">
                    Expires {formatDateTime(link.expiresAt)}
                  </Typography>
                </Box>
              )}

              {link.paidAt && link.paymentType === 'SMS' && (
                <Alert severity="success" icon={<DoneIcon fontSize="small" />} sx={{ mt: 1 }}>
                  Payment received on {formatDateTime(link.paidAt)}
                </Alert>
              )}

              {link.status === 'EXPIRED' && (
                <Alert severity="warning" icon={<WarningIcon fontSize="small" />} sx={{ mt: 1 }}>
                  Expired without payment on {formatDateTime(link.expiresAt)}
                </Alert>
              )}

              {link.status === 'CANCELED' && (
                <Alert severity="error" icon={<CancelIcon fontSize="small" />} sx={{ mt: 1 }}>
                  This link was manually cancelled
                </Alert>
              )}
            </Paper>

            {canWrite && (link.status === 'EXPIRED' || link.status === 'CANCELED') && (
              <Paper elevation={0} sx={{ border: '1px solid', borderColor: 'divider', borderRadius: 2, p: 3 }}>
                <Typography variant="h6" sx={{ fontWeight: 700, fontSize: '1rem', mb: 2 }}>{tObj.payByLinkDetail.quickActions}</Typography>
                <Divider sx={{ mb: 2 }} />
                {/* `prefill` читает `PayByLinkPage`: открывает форму создания с полями этой ссылки. */}
                <Button
                  fullWidth
                  variant="contained"
                  startIcon={<RepeatIcon />}
                  onClick={() => navigate('/pay-by-link', { state: { prefill: link } })}
                >
                  {tObj.payByLinkDetail.createSameLink}
                </Button>
              </Paper>
            )}

          </Stack>
        </Grid>

      </Grid>

      <Dialog open={qrOpen} onClose={() => setQrOpen(false)} maxWidth="xs" fullWidth>
        <DialogTitle sx={{ fontWeight: 700 }}>{tObj.payByLink.qrCode} · {link.shortCode}</DialogTitle>
        <DialogContent>
          <Stack spacing={2}>
            <LinkQrCode url={link.url} shortCode={link.shortCode} />
            <Typography variant="body2" sx={{ fontFamily: 'monospace', color: 'primary.main', wordBreak: 'break-all', textAlign: 'center' }}>
              {link.url}
            </Typography>
          </Stack>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2.5 }}>
          <Button onClick={() => setQrOpen(false)} variant="contained" fullWidth>
            {tObj.common.close}
          </Button>
        </DialogActions>
      </Dialog>

      {/* То же окно, что в списке ссылок (P3-5a). */}
      <ConfirmDialog
        open={cancelDialogOpen}
        maxWidth="xs"
        title={tObj.payByLink.cancelConfirmTitle}
        question={tObj.payByLink.cancelConfirmText}
        cancelLabel={tObj.payByLink.keepLink}
        confirmLabel={tObj.payByLinkDetail.cancelLink}
        confirmIcon={<CancelIcon />}
        busy={cancelBusy}
        onConfirm={handleCancel}
        onCancel={() => setCancelDialogOpen(false)}
      >
        <Box sx={{ mt: 2, p: 2, borderRadius: 1, border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover' }}>
          <Typography variant="body2" color="text.secondary">
            {tObj.payByLinkDetail.summary.shortCode}
          </Typography>
          <Typography variant="body2" sx={{ fontWeight: 700, fontFamily: 'monospace' }}>
            {link.shortCode}
          </Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
            {tObj.payByLink.table.amount}
          </Typography>
          <Typography variant="body2" sx={{ fontWeight: 700 }}>
            {formatCurrency(link.amount, link.currency)}
          </Typography>
        </Box>
      </ConfirmDialog>

      <ConfirmDialog
        open={restoreDialogOpen}
        maxWidth="xs"
        title={tObj.payByLinkDetail.restoreConfirmTitle}
        question={tObj.payByLinkDetail.restoreConfirmText}
        confirmLabel={tObj.payByLinkDetail.restoreLink}
        confirmColor="primary"
        confirmIcon={<RestoreIcon />}
        busy={restoreBusy}
        onConfirm={handleRestore}
        onCancel={() => setRestoreDialogOpen(false)}
      >
        <Box sx={{ mt: 2, p: 2, borderRadius: 1, border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover' }}>
          <Typography variant="body2" color="text.secondary">
            {tObj.payByLinkDetail.summary.shortCode}
          </Typography>
          <Typography variant="body2" sx={{ fontWeight: 700, fontFamily: 'monospace' }}>
            {link.shortCode}
          </Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
            {tObj.payByLink.table.amount}
          </Typography>
          <Typography variant="body2" sx={{ fontWeight: 700 }}>
            {formatCurrency(link.amount, link.currency)}
          </Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
            {tObj.payByLink.table.expires}
          </Typography>
          <Typography variant="body2" sx={{ fontWeight: 700 }}>
            {formatDateTime(link.expiresAt)}
          </Typography>
        </Box>
      </ConfirmDialog>

      <Snackbar
        open={!!snackbar}
        autoHideDuration={snackbar?.error ? 10000 : 3000}
        onClose={() => setSnackbar(null)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'center' }}
      >
        <Alert
          severity={snackbar?.error ? 'error' : 'success'}
          onClose={() => setSnackbar(null)}
          sx={{ width: '100%' }}
        >
          {snackbar?.text}
        </Alert>
      </Snackbar>
    </Box>
  );
};
