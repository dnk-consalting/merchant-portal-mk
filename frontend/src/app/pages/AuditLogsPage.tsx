import React, { useState, useEffect, useCallback } from 'react';
import {
  Box,
  Typography,
  Paper,
  Button,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  TextField,
  MenuItem,
  Stack,
  InputAdornment,
  CircularProgress,
  TablePagination,
  Alert,
  Tooltip,
} from '@mui/material';
import {
  History as HistoryIcon,
  Search as SearchIcon,
  Refresh as RefreshIcon,
  Download as DownloadIcon,
  VerifiedUser as IntegrityIcon,
  WarningAmber as AttentionIcon,
} from '@mui/icons-material';
import axios from 'axios';
import { useNavigate } from 'react-router';
import { apiClient } from '../api/client';
import { useLanguage } from '../context/LanguageContext';
import { useAuth } from '../context/AuthContext';
import { useDebounced } from '../hooks/useDebounced';
import { AUDIT_ACTIONS, AUDIT_ENTITIES, type AuditIntegrityReport } from '../types/audit';

import type { AuditLogDto, CompanyDto } from '../types/dto';

// Неподтверждённая операция не должна выглядеть успехом, а отказ эквайера — отказом в доступе.
const outcomeColor = (outcome?: string): 'success' | 'error' | 'warning' | 'info' | 'default' => {
  switch (outcome) {
    case 'SUCCESS': return 'success';
    case 'DENIED': return 'error';
    case 'UNRESOLVED': return 'warning';
    case 'DECLINED': return 'info';
    default: return 'default';
  }
};

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const DetailRow: React.FC<{ label: string; mono?: boolean; children: React.ReactNode }> = ({ label, mono, children }) => (
  <Box
    sx={{
      display: 'grid',
      gridTemplateColumns: { xs: '1fr', sm: '170px 1fr' },
      columnGap: 2,
      rowGap: 0.25,
      py: 1,
      borderBottom: '1px solid',
      borderColor: 'divider',
    }}
  >
    <Typography variant="body2" color="text.secondary">{label}</Typography>
    <Typography variant="body2" component="div" sx={{ fontFamily: mono ? 'monospace' : undefined, wordBreak: 'break-word' }}>
      {children}
    </Typography>
  </Box>
);

export const AuditLogsPage: React.FC = () => {
  const { tObj } = useLanguage();
  const navigate = useNavigate();
  const [auditLogsList, setAuditLogsList] = useState<AuditLogDto[]>([]);
  // Карточка берёт данные из строки списка, отдельного запроса нет.
  const [selectedLog, setSelectedLog] = useState<AuditLogDto | null>(null);
  const [loading, setLoading] = useState(true);
  const [searchQuery, setSearchQuery] = useState('');
  const [entityTypeFilter, setEntityTypeFilter] = useState('all');
  const [outcomeFilter, setOutcomeFilter] = useState('all');
  const [actionFilter, setActionFilter] = useState('all');
  const [userQuery, setUserQuery] = useState('');
  const [companyFilter, setCompanyFilter] = useState('all');
  const [companies, setCompanies] = useState<CompanyDto[]>([]);
  // Что требует внимания, решает сервер.
  const [attention, setAttention] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState('');
  // Проверка только для SYSTEM_ADMIN и AUDITOR: цепочка общая для всех компаний.
  const [integrity, setIntegrity] = useState<AuditIntegrityReport | null>(null);
  const [integrityBusy, setIntegrityBusy] = useState(false);
  const [fromDate, setFromDate] = useState('');
  const [toDate, setToDate] = useState('');
  // Ищет и фильтрует сервер: на клиенте есть только одна страница.
  const debouncedSearch = useDebounced(searchQuery, 300);

  const [page, setPage] = useState(0);
  const [rowsPerPage, setRowsPerPage] = useState(20);
  const [totalElements, setTotalElements] = useState(0);

  const outcomeLabels: Record<string, string> = {
    SUCCESS: tObj.auditLogs.outcomeSuccess,
    DENIED: tObj.auditLogs.outcomeDenied,
    UNRESOLVED: tObj.auditLogs.outcomeUnresolved,
    DECLINED: tObj.auditLogs.outcomeDeclined,
  };

  // Компанию выбирают только администратор и аудитор.
  const { user } = useAuth();
  const globalReader = user?.role === 'SYSTEM_ADMIN' || user?.role === 'AUDITOR';
  const debouncedUser = useDebounced(userQuery, 300);
  useEffect(() => {
    if (!globalReader) return;
    const controller = new AbortController();
    apiClient.get('/api/v1/companies', { params: { page: 0, size: 200 }, signal: controller.signal })
      .then(res => setCompanies(Array.isArray(res.data?.content) ? res.data.content : []))
      .catch(() => {});
    return () => controller.abort();
  }, [globalReader]);

  // Незнакомый код показываем как есть.
  const actionLabel = (code?: string): string =>
    (code && (tObj.auditLogs.actions as Record<string, string>)[code]) || code || '—';
  const entityLabel = (code?: string): string =>
    (code && (tObj.auditLogs.entities as Record<string, string>)[code]) || code || '—';
  const companyLabel = (companyId?: string): string => {
    if (!companyId) return '—';
    const name = companies.find(company => company.id === companyId)?.name;
    return name ? `${name} (${companyId})` : companyId;
  };

  // Своя карточка есть только у операции, платёжной ссылки и заказа выписки.
  const selectedTarget = (() => {
    const entityId = selectedLog?.entityId;
    if (!entityId) return null;
    if (selectedLog?.entityType === 'PROVIDER_ORDER') {
      return { path: `/transactions/ecommerce/${encodeURIComponent(entityId)}`, label: tObj.auditLogs.openEcomOrder };
    }
    if (!UUID_PATTERN.test(entityId)) return null;
    if (selectedLog?.entityType === 'TRANSACTION') {
      return { path: `/transactions/${entityId}`, label: tObj.auditLogs.openTransaction };
    }
    if (selectedLog?.entityType === 'PAYMENT_LINK') {
      return { path: `/pay-by-link/${entityId}`, label: tObj.auditLogs.openPaymentLink };
    }
    return null;
  })();

  // Фильтры общие для страницы и выгрузки: в файле то же, что отобрано на экране.
  const filterParams = useCallback((): Record<string, unknown> => {
    const params: Record<string, unknown> = {};
    if (debouncedSearch.trim()) params.search = debouncedSearch.trim();
    if (entityTypeFilter !== 'all') params.entityType = entityTypeFilter;
    if (outcomeFilter !== 'all') params.outcome = outcomeFilter;
    if (actionFilter !== 'all') params.action = actionFilter;
    if (debouncedUser.trim()) params.performedBy = debouncedUser.trim();
    if (globalReader && companyFilter !== 'all') params.companyId = companyFilter;
    // День считаем по времени пользователя: в UTC событие в 01:00 по Баку попало бы в другой день.
    if (fromDate) params.from = new Date(`${fromDate}T00:00:00`).toISOString();
    if (toDate) params.to = new Date(`${toDate}T23:59:59.999`).toISOString();
    if (attention) params.attention = true;
    return params;
  }, [debouncedSearch, entityTypeFilter, outcomeFilter, actionFilter, debouncedUser, globalReader, companyFilter,
    fromDate, toDate, attention]);

  const fetchAuditLogs = useCallback((signal?: AbortSignal) => {
    setLoading(true);
    apiClient.get('/api/v1/audit-logs', { params: { ...filterParams(), page, size: rowsPerPage }, signal })
      .then(res => {
        setAuditLogsList(Array.isArray(res.data?.content) ? res.data.content : []);
        setTotalElements(res.data?.totalElements ?? 0);
      })
      .catch(err => {
        if (axios.isCancel(err)) return;
        setAuditLogsList([]);
        setTotalElements(0);
      })
      .finally(() => {
        if (!signal?.aborted) setLoading(false);
      });
  }, [page, rowsPerPage, filterParams]);

  const handleIntegrityCheck = async () => {
    if (integrityBusy) return;
    setIntegrityBusy(true);
    setExportError('');
    try {
      const res = await apiClient.post<AuditIntegrityReport>('/api/v1/audit-logs/integrity-checks');
      setIntegrity(res.data);
      // Проверка сама пишет запись в журнал, поэтому список перечитываем.
      setReloadKey(k => k + 1);
    } catch (err: unknown) {
      const message = axios.isAxiosError(err) ? err.response?.data?.message : undefined;
      setExportError(typeof message === 'string' && message ? message : tObj.auditLogs.integrityFailed);
    } finally {
      setIntegrityBusy(false);
    }
  };

  const problemLabel = (kind: string): string =>
    (tObj.auditLogs.integrityProblems as Record<string, string>)[kind] || kind;

  // CSV собирает сервер. Его отказ приходит как JSON внутри Blob.
  const handleExport = async () => {
    if (exporting) return;
    setExporting(true);
    setExportError('');
    try {
      const res = await apiClient.get<Blob>('/api/v1/audit-logs/export', { params: filterParams(), responseType: 'blob' });
      const disposition = String(res.headers['content-disposition'] ?? '');
      const fileName = /filename="([^"]+)"/.exec(disposition)?.[1] ?? 'audit-log.csv';
      const url = URL.createObjectURL(res.data);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = fileName;
      anchor.click();
      URL.revokeObjectURL(url);
    } catch (err: unknown) {
      let message: string | null = null;
      if (axios.isAxiosError(err) && err.response?.data instanceof Blob) {
        try {
          const parsed: unknown = JSON.parse(await err.response.data.text());
          if (parsed && typeof parsed === 'object' && typeof (parsed as { message?: unknown }).message === 'string') {
            message = (parsed as { message: string }).message;
          }
        } catch {
          message = null;
        }
      }
      setExportError(message ?? tObj.auditLogs.exportFailed);
    } finally {
      setExporting(false);
    }
  };

  // Прошлый запрос отменяем, иначе его поздний ответ затрёт более свежий. «Обновить» идёт тем же путём.
  const [reloadKey, setReloadKey] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    fetchAuditLogs(controller.signal);
    return () => controller.abort();
  }, [fetchAuditLogs, reloadKey]);

  return (
    <Box>
      <Box sx={{ mb: 4, display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 2 }}>
        <Box>
          <Typography variant="h4" sx={{ fontWeight: 600, mb: 0.5, display: 'flex', alignItems: 'center', gap: 1.5 }}>
            <HistoryIcon color="primary" fontSize="large" />
            {tObj.auditLogs.title}
          </Typography>
          <Typography variant="body1" color="text.secondary">
            {tObj.auditLogs.subtitle}
          </Typography>
        </Box>
        <Stack direction="row" spacing={1.5}>
          {globalReader && (
            <Button variant="outlined" startIcon={<IntegrityIcon />} onClick={handleIntegrityCheck} disabled={integrityBusy}>
              {integrityBusy ? tObj.common.loading : tObj.auditLogs.integrityAction}
            </Button>
          )}
          <Tooltip title={tObj.auditLogs.exportHint}>
            <span>
              <Button variant="outlined" startIcon={<DownloadIcon />} onClick={handleExport} disabled={exporting}>
                {exporting ? tObj.common.loading : tObj.auditLogs.exportAction}
              </Button>
            </span>
          </Tooltip>
          <Button variant="outlined" startIcon={<RefreshIcon />} onClick={() => setReloadKey(k => k + 1)}>
            {tObj.common.refresh}
          </Button>
        </Stack>
      </Box>
      {exportError && (
        <Alert severity="error" sx={{ mb: 3 }} onClose={() => setExportError('')}>{exportError}</Alert>
      )}

      <Paper elevation={0} sx={{ p: 2, mb: 3, border: '1px solid', borderColor: 'divider', display: 'flex', gap: 2, flexWrap: 'wrap' }}>
        <TextField
          size="small"
          placeholder={tObj.auditLogs.searchPlaceholder}
          value={searchQuery}
          onChange={e => { setSearchQuery(e.target.value); setPage(0); }}
          sx={{ minWidth: 320 }}
          InputProps={{
            startAdornment: (
              <InputAdornment position="start">
                <SearchIcon fontSize="small" />
              </InputAdornment>
            ),
          }}
        />
        <TextField
          select
          size="small"
          label={tObj.auditLogs.filterEntity}
          value={entityTypeFilter}
          onChange={e => { setEntityTypeFilter(e.target.value); setPage(0); }}
          sx={{ minWidth: 200 }}
        >
          <MenuItem value="all">{tObj.common.all}</MenuItem>
          {/* AUTH — входы, блокировки, лимит по IP, кража refresh-токена; AUDIT_LOG — отказы в чтении журнала. */}
          {AUDIT_ENTITIES.map(code => <MenuItem key={code} value={code}>{tObj.auditLogs.entities[code]}</MenuItem>)}
        </TextField>
        <TextField
          select
          size="small"
          label={tObj.auditLogs.filterAction}
          value={actionFilter}
          onChange={e => { setActionFilter(e.target.value); setPage(0); }}
          sx={{ minWidth: 180 }}
        >
          <MenuItem value="all">{tObj.common.all}</MenuItem>
          {AUDIT_ACTIONS.map(code => <MenuItem key={code} value={code}>{tObj.auditLogs.actions[code]}</MenuItem>)}
        </TextField>
        <TextField
          size="small"
          label={tObj.auditLogs.filterUser}
          value={userQuery}
          onChange={e => { setUserQuery(e.target.value); setPage(0); }}
          sx={{ minWidth: 200 }}
        />
        {globalReader && (
          <TextField
            select
            size="small"
            label={tObj.auditLogs.filterCompany}
            value={companyFilter}
            onChange={e => { setCompanyFilter(e.target.value); setPage(0); }}
            sx={{ minWidth: 200 }}
          >
            <MenuItem value="all">{tObj.common.all}</MenuItem>
            {companies.map(company => <MenuItem key={company.id} value={company.id}>{company.name}</MenuItem>)}
          </TextField>
        )}
        <TextField
          select
          size="small"
          label={tObj.auditLogs.filterOutcome}
          value={outcomeFilter}
          onChange={e => { setOutcomeFilter(e.target.value); setPage(0); }}
          sx={{ minWidth: 180 }}
        >
          <MenuItem value="all">{tObj.common.all}</MenuItem>
          <MenuItem value="SUCCESS">{tObj.auditLogs.outcomeSuccess}</MenuItem>
          <MenuItem value="DENIED">{tObj.auditLogs.outcomeDenied}</MenuItem>
          <MenuItem value="UNRESOLVED">{tObj.auditLogs.outcomeUnresolved}</MenuItem>
          <MenuItem value="DECLINED">{tObj.auditLogs.outcomeDeclined}</MenuItem>
        </TextField>
        <TextField
          size="small"
          type="date"
          label={tObj.auditLogs.dateFrom}
          value={fromDate}
          onChange={e => { setFromDate(e.target.value); setPage(0); }}
          InputLabelProps={{ shrink: true }}
          sx={{ minWidth: 170 }}
        />
        <TextField
          size="small"
          type="date"
          label={tObj.auditLogs.dateTo}
          value={toDate}
          onChange={e => { setToDate(e.target.value); setPage(0); }}
          InputLabelProps={{ shrink: true }}
          sx={{ minWidth: 170 }}
        />
        <Tooltip title={tObj.auditLogs.attentionHint}>
          <Chip
            icon={<AttentionIcon />}
            label={tObj.auditLogs.attention}
            color={attention ? 'warning' : 'default'}
            variant={attention ? 'filled' : 'outlined'}
            onClick={() => { setAttention(value => !value); setPage(0); }}
            sx={{ alignSelf: 'center' }}
          />
        </Tooltip>
      </Paper>

      <TableContainer component={Paper} variant="outlined">
        {loading ? (
          <Box sx={{ p: 6, textAlign: 'center' }}>
            <CircularProgress />
          </Box>
        ) : (
          <Table>
            <TableHead>
              <TableRow sx={{ bgcolor: 'action.hover' }}>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.timestamp}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.action}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.outcome}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.user}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.ip}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.resource}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.auditLogs.entityId}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{tObj.common.details}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {auditLogsList.map((log: AuditLogDto) => (
                <TableRow
                  key={log.id || Math.random()}
                  hover
                  tabIndex={0}
                  onClick={() => setSelectedLog(log)}
                  onKeyDown={e => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      setSelectedLog(log);
                    }
                  }}
                  sx={{ cursor: 'pointer' }}
                >
                  <TableCell sx={{ fontSize: '0.8rem', whiteSpace: 'nowrap' }}>
                    {log.createdAt ? new Date(log.createdAt).toLocaleString() : 'N/A'}
                  </TableCell>
                  <TableCell>
                    <Chip label={actionLabel(log.action)} size="small" color="info" variant="outlined" />
                  </TableCell>
                  <TableCell>
                    <Chip
                      label={outcomeLabels[log.outcome as string] || log.outcome || '—'}
                      size="small"
                      color={outcomeColor(log.outcome)}
                      variant={log.outcome === 'SUCCESS' ? 'outlined' : 'filled'}
                    />
                  </TableCell>
                  <TableCell sx={{ fontWeight: 600 }}>{log.performedBy || 'System'}</TableCell>
                  <TableCell sx={{ fontFamily: 'monospace', fontSize: '0.8rem' }}>{log.clientIp || '—'}</TableCell>
                  <TableCell>{entityLabel(log.entityType)}</TableCell>
                  <TableCell sx={{ fontFamily: 'monospace', fontSize: '0.8rem' }}>{log.entityId || '—'}</TableCell>
                  <TableCell sx={{ fontSize: '0.8rem', color: 'text.secondary' }}>{log.details || '—'}</TableCell>
                </TableRow>
              ))}
              {auditLogsList.length === 0 && (
                <TableRow>
                  <TableCell colSpan={8} align="center" sx={{ py: 6 }}>
                    <Typography color="text.secondary">{tObj.auditLogs.empty}</Typography>
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        )}
        <TablePagination
          rowsPerPageOptions={[10, 20, 50, 100]}
          component="div"
          count={totalElements}
          rowsPerPage={rowsPerPage}
          page={page}
          onPageChange={(_, p) => setPage(p)}
          onRowsPerPageChange={e => { setRowsPerPage(parseInt(e.target.value, 10)); setPage(0); }}
        />
      </TableContainer>

      <Dialog open={integrity !== null} onClose={() => setIntegrity(null)} maxWidth="sm" fullWidth>
        {integrity && (
          <>
            <DialogTitle sx={{ fontWeight: 700 }}>{tObj.auditLogs.integrityTitle}</DialogTitle>
            <DialogContent dividers>
              <Alert severity={integrity.intact ? 'success' : 'error'} sx={{ mb: 2 }}>
                {integrity.intact ? tObj.auditLogs.integrityIntact : tObj.auditLogs.integrityBroken}
              </Alert>
              <DetailRow label={tObj.auditLogs.integrityChecked}>{integrity.checkedRecords}</DetailRow>
              <DetailRow label={tObj.auditLogs.integrityHead} mono>{integrity.headSeq}</DetailRow>
              <DetailRow label={tObj.auditLogs.integrityStartedAt}>
                {integrity.chainStartedAt ? new Date(integrity.chainStartedAt).toLocaleString() : '—'}
              </DetailRow>
              <DetailRow label={tObj.auditLogs.integrityNotCovered}>{integrity.notCovered}</DetailRow>
              <DetailRow label={tObj.auditLogs.integrityUnsealed}>{integrity.unsealedRecords}</DetailRow>
              {integrity.problems.length > 0 && (
                <Stack spacing={1} sx={{ mt: 2 }}>
                  {integrity.problems.map((problem, index) => (
                    <Box key={`${problem.kind}-${problem.seq ?? index}`}
                         sx={{ p: 1.5, borderRadius: 1, border: '1px solid', borderColor: 'error.light' }}>
                      <Typography variant="body2" sx={{ fontWeight: 700 }}>
                        {problemLabel(problem.kind)}{problem.seq !== null ? ` · #${problem.seq}` : ''}
                      </Typography>
                      {problem.auditId && (
                        <Typography variant="caption" sx={{ fontFamily: 'monospace', display: 'block' }}>
                          {problem.auditId}
                        </Typography>
                      )}
                      <Typography variant="caption" color="text.secondary">{problem.detail}</Typography>
                    </Box>
                  ))}
                  {integrity.problemsTruncated && (
                    <Typography variant="caption" color="text.secondary">{tObj.auditLogs.integrityMore}</Typography>
                  )}
                </Stack>
              )}
            </DialogContent>
            <DialogActions>
              <Button variant="contained" onClick={() => setIntegrity(null)}>{tObj.common.close}</Button>
            </DialogActions>
          </>
        )}
      </Dialog>

      <Dialog open={selectedLog !== null} onClose={() => setSelectedLog(null)} maxWidth="sm" fullWidth>
        {selectedLog && (
          <>
            <DialogTitle sx={{ fontWeight: 700 }}>{tObj.auditLogs.detailsTitle}</DialogTitle>
            <DialogContent dividers>
              <Stack direction="row" spacing={1} sx={{ mb: 1 }}>
                <Chip label={actionLabel(selectedLog.action)} size="small" color="info" variant="outlined" />
                <Chip
                  label={outcomeLabels[selectedLog.outcome as string] || selectedLog.outcome || '—'}
                  size="small"
                  color={outcomeColor(selectedLog.outcome)}
                  variant={selectedLog.outcome === 'SUCCESS' ? 'outlined' : 'filled'}
                />
              </Stack>
              <DetailRow label={tObj.auditLogs.timestamp}>
                {selectedLog.createdAt ? (
                  <>
                    {new Date(selectedLog.createdAt).toLocaleString()}
                    <Typography component="span" variant="caption" color="text.secondary" sx={{ display: 'block', fontFamily: 'monospace' }}>
                      {selectedLog.createdAt}
                    </Typography>
                  </>
                ) : '—'}
              </DetailRow>
              <DetailRow label={tObj.auditLogs.user}>{selectedLog.performedBy || 'System'}</DetailRow>
              <DetailRow label={tObj.auditLogs.ip} mono>{selectedLog.clientIp || '—'}</DetailRow>
              <DetailRow label={tObj.auditLogs.company} mono>{companyLabel(selectedLog.companyId)}</DetailRow>
              <DetailRow label={tObj.auditLogs.resource}>{entityLabel(selectedLog.entityType)}</DetailRow>
              <DetailRow label={tObj.auditLogs.entityId} mono>{selectedLog.entityId || '—'}</DetailRow>
              <DetailRow label={tObj.auditLogs.recordId} mono>{selectedLog.id ?? '—'}</DetailRow>
              {/* По traceId ищут строки логов сервиса. */}
              <DetailRow label={tObj.auditLogs.traceId} mono>{selectedLog.traceId || '—'}</DetailRow>
              <Typography variant="body2" color="text.secondary" sx={{ mt: 2, mb: 1 }}>
                {tObj.common.details}
              </Typography>
              <Box
                sx={{
                  p: 1.5,
                  bgcolor: 'action.hover',
                  borderRadius: 1,
                  fontFamily: 'monospace',
                  fontSize: '0.8rem',
                  whiteSpace: 'pre-wrap',
                  wordBreak: 'break-word',
                }}
              >
                {selectedLog.details || '—'}
              </Box>
            </DialogContent>
            <DialogActions>
              {selectedTarget && (
                <Button onClick={() => navigate(selectedTarget.path)}>{selectedTarget.label}</Button>
              )}
              <Button variant="contained" onClick={() => setSelectedLog(null)}>{tObj.common.close}</Button>
            </DialogActions>
          </>
        )}
      </Dialog>
    </Box>
  );
};
