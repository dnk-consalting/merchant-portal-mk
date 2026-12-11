import React, { useState, useEffect, useCallback } from 'react';
import axios from 'axios';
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
  DialogTitle,
  DialogContent,
  DialogActions,
  TextField,
  MenuItem,
  Stack,
  Alert,
  CircularProgress,
  TablePagination,
  Autocomplete,
  FormControlLabel,
  Switch,
  IconButton,
  Tooltip,
} from '@mui/material';
import {
  Add as AddIcon,
  Refresh as RefreshIcon,
  VpnKey as ApiKeyIcon,
  ContentCopy as CopyIcon,
  Block as RevokeIcon,
} from '@mui/icons-material';
import { apiClient } from '../api/client';
import { useLanguage } from '../context/LanguageContext';
import { ConfirmDialog } from '../components/ConfirmDialog';
import type { ApiClientDto, ApiClientSecretDto, CompanyDto, TerminalOptionDto } from '../types/dto';
import { terminalOptionLabel } from '../utils/terminals';
import { formatDateTime } from '../utils/format';

type CreateForm = { name: string; companyId: string; terminalIds: number[]; dmsLinksAllowed: boolean };
type EditForm = { name: string; terminalIds: number[]; dmsLinksAllowed: boolean };

const EMPTY_CREATE: CreateForm = { name: '', companyId: '', terminalIds: [], dmsLinksAllowed: false };

const sameIds = (a: readonly number[], b: readonly number[]): boolean => {
  if (a.length !== b.length) return false;
  const left = [...a].sort((x, y) => x - y);
  const right = [...b].sort((x, y) => x - y);
  return left.every((id, i) => id === right[i]);
};

const toDate = (value?: string | null): Date | null => (value ? new Date(value) : null);

/** Клиенты внешнего API: выпуск, правка, новый секрет, отзыв. Только SYSTEM_ADMIN, права проверяет бэкенд. */
export const ApiClientsPage: React.FC = () => {
  const { tObj } = useLanguage();
  const t = tObj.apiClients;

  const [clients, setClients] = useState<ApiClientDto[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [companies, setCompanies] = useState<CompanyDto[]>([]);
  const [terminalOptions, setTerminalOptions] = useState<TerminalOptionDto[]>([]);
  const [companyFilter, setCompanyFilter] = useState('');
  const [page, setPage] = useState(0);
  const [rowsPerPage, setRowsPerPage] = useState(20);
  const [totalElements, setTotalElements] = useState(0);
  const [notice, setNotice] = useState('');

  const [createOpen, setCreateOpen] = useState(false);
  const [createForm, setCreateForm] = useState<CreateForm>(EMPTY_CREATE);
  const [createError, setCreateError] = useState('');
  const [creating, setCreating] = useState(false);

  // Секрет живёт только в состоянии этого окна: в хранилище браузера и в адрес его не класть.
  const [issued, setIssued] = useState<ApiClientSecretDto | null>(null);
  const [copiedField, setCopiedField] = useState('');

  // Сначала форма, потом подтверждение со списком изменений.
  const [editing, setEditing] = useState<ApiClientDto | null>(null);
  const [editForm, setEditForm] = useState<EditForm>({ name: '', terminalIds: [], dmsLinksAllowed: false });
  const [editError, setEditError] = useState('');
  const [editConfirm, setEditConfirm] = useState<string[] | null>(null);
  const [editBusy, setEditBusy] = useState(false);

  // Новый секрет останавливает систему мерчанта, отзыв необратим: оба только через подтверждение.
  const [pendingSecret, setPendingSecret] = useState<ApiClientDto | null>(null);
  const [pendingRevoke, setPendingRevoke] = useState<ApiClientDto | null>(null);
  const [actionBusy, setActionBusy] = useState(false);

  const fetchClients = useCallback((signal?: AbortSignal) => {
    setLoading(true);
    setLoadFailed(false);
    const params: Record<string, unknown> = { page, size: rowsPerPage };
    if (companyFilter) params.companyId = companyFilter;
    apiClient.get('/api/v1/api-clients', { params, signal })
      .then(res => {
        const content = Array.isArray(res.data?.content) ? res.data.content : [];
        setClients(content);
        setTotalElements(res.data?.totalElements ?? content.length);
      })
      .catch(err => {
        if (axios.isCancel(err)) return;
        setClients([]);
        setTotalElements(0);
        setLoadFailed(true);
      })
      .finally(() => {
        if (!signal?.aborted) setLoading(false);
      });
  }, [page, rowsPerPage, companyFilter]);

  // Прошлый запрос отменяем, иначе его поздний ответ затрёт более свежий.
  useEffect(() => {
    const controller = new AbortController();
    fetchClients(controller.signal);
    return () => controller.abort();
  }, [fetchClients]);

  useEffect(() => {
    const controller = new AbortController();
    // 200 — наибольший размер страницы на сервере.
    apiClient.get('/api/v1/companies', { params: { page: 0, size: 200 }, signal: controller.signal })
      .then(res => setCompanies(Array.isArray(res.data?.content) ? res.data.content : []))
      .catch(() => {});
    apiClient.get<TerminalOptionDto[]>('/api/v1/terminals/options', { signal: controller.signal })
      .then(res => setTerminalOptions(Array.isArray(res.data) ? res.data : []))
      .catch(() => {});
    return () => controller.abort();
  }, []);

  const companyName = (companyId?: string): string => {
    if (!companyId) return '—';
    const company = companies.find(c => c.id === companyId);
    return company ? company.name : companyId;
  };

  // Номер у провайдера и рядом номер в портале: в запросах API терминал называют номером портала.
  const terminalWithId = (option: TerminalOptionDto): string => `${terminalOptionLabel(option)} · ${option.id}`;

  const terminalNames = (ids: readonly number[]): string => {
    if (ids.length === 0) return '—';
    return ids.map(id => {
      const option = terminalOptions.find(o => o.id === id);
      return option ? terminalWithId(option) : String(id);
    }).join(', ');
  };

  const statusLabel = (status?: string): string =>
    status === 'ACTIVE' || status === 'REVOKED' ? t.statuses[status] : (status || '—');

  const dmsText = (allowed: boolean): string => (allowed ? t.dmsAllowed : t.dmsForbidden);

  // Только терминалы компании клиента: чужие сервер отклонит.
  const terminalPicker = (companyId: string, value: number[], onChange: (ids: number[]) => void, disabled = false) => {
    const options = companyId ? terminalOptions.filter(o => o.companyId === companyId) : [];
    return (
      <Autocomplete
        multiple
        disabled={disabled}
        options={options}
        value={options.filter(o => value.includes(o.id))}
        onChange={(_, selected) => onChange(selected.map(o => o.id))}
        getOptionLabel={o => terminalWithId(o)}
        isOptionEqualToValue={(a, b) => a.id === b.id}
        noOptionsText={t.noCompanyTerminals}
        renderInput={params => <TextField {...params} label={`${t.terminals} *`} helperText={t.terminalsHint} />}
      />
    );
  };

  const dmsSwitch = (checked: boolean, onChange: (checked: boolean) => void, disabled = false) => (
    <Box>
      <FormControlLabel
        control={<Switch checked={checked} disabled={disabled} onChange={e => onChange(e.target.checked)} />}
        label={t.dmsLinksSwitch}
      />
      <Typography variant="caption" color="text.secondary" sx={{ display: 'block' }}>
        {t.dmsLinksHint}
      </Typography>
    </Box>
  );

  const handleOpenCreate = () => {
    setCreateError('');
    setCreateForm({ ...EMPTY_CREATE, companyId: companyFilter });
    setCreateOpen(true);
  };

  const handleCreate = async () => {
    if (creating) return;
    if (!createForm.name.trim() || !createForm.companyId) {
      setCreateError(t.formIncomplete);
      return;
    }
    if (createForm.terminalIds.length === 0) {
      setCreateError(t.terminalsRequired);
      return;
    }
    setCreateError('');
    setCreating(true);
    try {
      const res = await apiClient.post<ApiClientSecretDto>('/api/v1/api-clients', {
        name: createForm.name.trim(),
        companyId: createForm.companyId,
        terminalIds: createForm.terminalIds,
        dmsLinksAllowed: createForm.dmsLinksAllowed,
      });
      setCreateOpen(false);
      setCopiedField('');
      setIssued(res.data);
      // Перечитываем список: новый клиент может быть на другой странице.
      fetchClients();
    } catch (err: any) {
      setCreateError(err.response?.data?.message || t.createFailed);
    } finally {
      setCreating(false);
    }
  };

  const handleOpenEdit = (client: ApiClientDto) => {
    setEditError('');
    setEditing(client);
    setEditForm({ name: client.name, terminalIds: client.terminalIds ?? [], dmsLinksAllowed: client.dmsLinksAllowed });
  };

  // Без изменений запрос не шлём.
  const pendingChanges = (): string[] => {
    if (!editing) return [];
    const changes: string[] = [];
    if (editForm.name.trim() !== editing.name) {
      changes.push(`${t.name}: ${editing.name} → ${editForm.name.trim()}`);
    }
    if (!sameIds(editForm.terminalIds, editing.terminalIds ?? [])) {
      changes.push(`${t.terminals}: ${terminalNames(editing.terminalIds ?? [])} → ${terminalNames(editForm.terminalIds)}`);
    }
    if (editForm.dmsLinksAllowed !== editing.dmsLinksAllowed) {
      changes.push(`${t.dmsLinks}: ${dmsText(editing.dmsLinksAllowed)} → ${dmsText(editForm.dmsLinksAllowed)}`);
    }
    return changes;
  };

  const handleAskUpdate = () => {
    if (!editing) return;
    if (!editForm.name.trim()) {
      setEditError(t.formIncomplete);
      return;
    }
    if (editForm.terminalIds.length === 0) {
      setEditError(t.terminalsRequired);
      return;
    }
    setEditError('');
    const changes = pendingChanges();
    if (changes.length === 0) {
      setEditing(null);
      setNotice(t.editNothingChanged);
      return;
    }
    setEditConfirm(changes);
  };

  const replaceInList = (client: ApiClientDto) => setClients(prev => prev.map(c => (c.id === client.id ? client : c)));

  const handleUpdate = async () => {
    if (!editing || editBusy) return;
    setEditBusy(true);
    try {
      // Только изменённые поля: правка без изменений в журнал не идёт.
      const payload: Record<string, string | number[] | boolean> = {};
      if (editForm.name.trim() !== editing.name) payload.name = editForm.name.trim();
      if (!sameIds(editForm.terminalIds, editing.terminalIds ?? [])) payload.terminalIds = editForm.terminalIds;
      if (editForm.dmsLinksAllowed !== editing.dmsLinksAllowed) payload.dmsLinksAllowed = editForm.dmsLinksAllowed;
      const res = await apiClient.patch<ApiClientDto>(`/api/v1/api-clients/${editing.id}`, payload);
      replaceInList(res.data);
      setEditing(null);
      setNotice(t.updated);
    } catch (err: any) {
      // Отказ оставляем в окне правки: там форма, которую нужно исправить.
      setEditError(err.response?.data?.message || t.updateFailed);
    } finally {
      setEditBusy(false);
      setEditConfirm(null);
    }
  };

  const handleNewSecret = async () => {
    if (!pendingSecret || actionBusy) return;
    setActionBusy(true);
    try {
      const res = await apiClient.post<ApiClientSecretDto>(`/api/v1/api-clients/${pendingSecret.id}/secret`);
      replaceInList(res.data.client);
      setEditing(null);
      setCopiedField('');
      setIssued(res.data);
    } catch (err: any) {
      setEditError(err.response?.data?.message || t.newSecretFailed);
    } finally {
      setActionBusy(false);
      setPendingSecret(null);
    }
  };

  const handleRevoke = async () => {
    if (!pendingRevoke || actionBusy) return;
    setActionBusy(true);
    try {
      const res = await apiClient.post<ApiClientDto>(`/api/v1/api-clients/${pendingRevoke.id}/revoke`);
      replaceInList(res.data);
      setEditing(null);
      setNotice(t.revokedNotice);
    } catch (err: any) {
      setEditError(err.response?.data?.message || t.revokeFailed);
    } finally {
      setActionBusy(false);
      setPendingRevoke(null);
    }
  };

  const copy = async (field: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value);
      setCopiedField(field);
    } catch {
      // Буфер обмена запрещён, но значение видно на экране.
      setCopiedField('');
    }
  };

  const copyable = (field: string, label: string, value: string) => (
    <Box>
      <Typography variant="caption" color="text.secondary">{label}</Typography>
      <Box sx={{
        display: 'flex', alignItems: 'center', gap: 1, p: 1.5, borderRadius: 1,
        border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover',
      }}>
        <Typography variant="body2" sx={{ fontFamily: 'monospace', fontWeight: 600, wordBreak: 'break-all', flexGrow: 1 }}>
          {value}
        </Typography>
        <Tooltip title={copiedField === field ? tObj.common.copied : tObj.common.copy}>
          <IconButton size="small" onClick={() => copy(field, value)} aria-label={`${tObj.common.copy}: ${label}`}>
            <CopyIcon fontSize="small" />
          </IconButton>
        </Tooltip>
      </Box>
    </Box>
  );

  const clientCard = (client: ApiClientDto) => (
    <Box sx={{ mt: 2, p: 2, borderRadius: 1, border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover' }}>
      <Typography variant="body2" sx={{ fontWeight: 700 }}>{client.name}</Typography>
      <Typography variant="body2" sx={{ fontFamily: 'monospace', color: 'text.secondary' }}>
        {client.clientId} · {companyName(client.companyId)}
      </Typography>
    </Box>
  );

  const revoked = editing !== null && editing.status !== 'ACTIVE';

  return (
    <Box>
      <Box sx={{ mb: 4, display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 2 }}>
        <Box>
          <Typography variant="h4" sx={{ fontWeight: 600, mb: 0.5, display: 'flex', alignItems: 'center', gap: 1.5 }}>
            <ApiKeyIcon color="primary" fontSize="large" />
            {t.title}
          </Typography>
          <Typography variant="body1" color="text.secondary">{t.subtitle}</Typography>
        </Box>
        <Stack direction="row" spacing={2}>
          <Button variant="outlined" startIcon={<RefreshIcon />} onClick={() => fetchClients()}>
            {tObj.common.refresh}
          </Button>
          <Button variant="contained" startIcon={<AddIcon />} onClick={handleOpenCreate}>
            {t.addClient}
          </Button>
        </Stack>
      </Box>

      {notice && (
        <Alert severity="info" sx={{ mb: 3 }} onClose={() => setNotice('')}>{notice}</Alert>
      )}
      {loadFailed && (
        <Alert severity="error" sx={{ mb: 3 }}>{tObj.common.loadFailed}</Alert>
      )}

      <Paper elevation={0} sx={{ p: 2, mb: 3, border: '1px solid', borderColor: 'divider' }}>
        <TextField
          select
          size="small"
          label={t.company}
          value={companyFilter}
          onChange={e => { setCompanyFilter(e.target.value); setPage(0); }}
          SelectProps={{ displayEmpty: true }}
          InputLabelProps={{ shrink: true }}
          sx={{ minWidth: 280 }}
        >
          <MenuItem value="">{t.allCompanies}</MenuItem>
          {companies.map(c => (
            <MenuItem key={c.id} value={c.id}>{c.name} ({c.id})</MenuItem>
          ))}
        </TextField>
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
                <TableCell sx={{ fontWeight: 700 }}>{t.name}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{t.clientId}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{t.company}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{t.terminals}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{t.status}</TableCell>
                <TableCell sx={{ fontWeight: 700 }}>{t.created}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {clients.length === 0 && (
                <TableRow>
                  <TableCell colSpan={6} sx={{ textAlign: 'center', color: 'text.secondary', py: 4 }}>
                    {t.empty}
                  </TableCell>
                </TableRow>
              )}
              {clients.map(client => (
                <TableRow
                  key={client.id}
                  hover
                  onClick={() => handleOpenEdit(client)}
                  onKeyDown={e => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      handleOpenEdit(client);
                    }
                  }}
                  tabIndex={0}
                  sx={{ cursor: 'pointer' }}
                >
                  <TableCell sx={{ fontWeight: 600 }}>{client.name}</TableCell>
                  <TableCell sx={{ fontFamily: 'monospace' }}>{client.clientId}</TableCell>
                  <TableCell>{companyName(client.companyId)}</TableCell>
                  <TableCell>
                    <Typography variant="body2">{terminalNames(client.terminalIds ?? [])}</Typography>
                    {client.dmsLinksAllowed && (
                      <Chip label={t.dmsLinks} size="small" variant="outlined" sx={{ mt: 0.5 }} />
                    )}
                  </TableCell>
                  <TableCell>
                    <Chip
                      label={statusLabel(client.status)}
                      color={client.status === 'ACTIVE' ? 'success' : 'default'}
                      size="small"
                    />
                  </TableCell>
                  <TableCell>{formatDateTime(toDate(client.createdAt))}</TableCell>
                </TableRow>
              ))}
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

      <Dialog open={createOpen} onClose={() => { if (!creating) setCreateOpen(false); }} maxWidth="xs" fullWidth>
        <DialogTitle sx={{ fontWeight: 700 }}>{t.createDialogTitle}</DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ mt: 1 }}>
            {createError && <Alert severity="error">{createError}</Alert>}
            <TextField
              label={t.name}
              value={createForm.name}
              onChange={e => setCreateForm(f => ({ ...f, name: e.target.value }))}
              placeholder={t.namePlaceholder}
              inputProps={{ maxLength: 255 }}
              fullWidth
              required
            />
            <TextField
              select
              label={t.company}
              value={createForm.companyId}
              // Терминалы прежней компании новой не принадлежат.
              onChange={e => setCreateForm(f => ({ ...f, companyId: e.target.value, terminalIds: [] }))}
              fullWidth
              required
            >
              {companies.map(c => (
                <MenuItem key={c.id} value={c.id}>{c.name} ({c.id})</MenuItem>
              ))}
            </TextField>
            {terminalPicker(createForm.companyId, createForm.terminalIds,
              ids => setCreateForm(f => ({ ...f, terminalIds: ids })))}
            {dmsSwitch(createForm.dmsLinksAllowed, checked => setCreateForm(f => ({ ...f, dmsLinksAllowed: checked })))}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setCreateOpen(false)} disabled={creating}>{tObj.common.cancel}</Button>
          <Button variant="contained" onClick={handleCreate} disabled={creating}>
            {creating ? tObj.common.loading : tObj.common.create}
          </Button>
        </DialogActions>
      </Dialog>

      {/* Закрывается только кнопкой: случайный клик мимо окна стоил бы секрета, второй раз его не показать. */}
      <Dialog open={issued !== null} maxWidth="sm" fullWidth>
        <DialogTitle sx={{ fontWeight: 700 }}>{t.secretTitle}</DialogTitle>
        <DialogContent>
          {issued && (
            <Stack spacing={2} sx={{ mt: 1 }}>
              <Typography variant="body2">{t.secretText}</Typography>
              {copyable('clientId', t.clientId, issued.client.clientId)}
              {copyable('clientSecret', t.secretLabel, issued.clientSecret)}
              {copyable('terminals', t.terminalIdsLabel, [...issued.client.terminalIds].sort((a, b) => a - b).join(', '))}
              <Alert severity="warning">{t.secretOnce}</Alert>
            </Stack>
          )}
        </DialogContent>
        <DialogActions>
          <Button variant="contained" onClick={() => setIssued(null)}>{t.secretSaved}</Button>
        </DialogActions>
      </Dialog>

      <Dialog open={editing !== null} onClose={() => { if (!editBusy) setEditing(null); }} maxWidth="xs" fullWidth>
        <DialogTitle sx={{ fontWeight: 700 }}>
          {t.editDialogTitle}
          {editing && (
            <Box component="span" sx={{ display: 'block', fontFamily: 'monospace', fontSize: '0.875rem', fontWeight: 400, color: 'text.secondary' }}>
              {editing.clientId}
            </Box>
          )}
        </DialogTitle>
        <DialogContent>
          {editing && (
            <Stack spacing={2} sx={{ mt: 1 }}>
              {editError && <Alert severity="error">{editError}</Alert>}
              {revoked && <Alert severity="warning">{t.revokedHint}</Alert>}
              <TextField
                label={t.name}
                value={editForm.name}
                onChange={e => setEditForm(f => ({ ...f, name: e.target.value }))}
                inputProps={{ maxLength: 255 }}
                disabled={revoked}
                fullWidth
                required
              />
              {/* Компанию клиента не сменить: его ссылки заведены на её терминалах. */}
              <TextField label={t.company} value={companyName(editing.companyId)} disabled fullWidth />
              {terminalPicker(editing.companyId, editForm.terminalIds,
                ids => setEditForm(f => ({ ...f, terminalIds: ids })), revoked)}
              {dmsSwitch(editForm.dmsLinksAllowed,
                checked => setEditForm(f => ({ ...f, dmsLinksAllowed: checked })), revoked)}
              <Box>
                <Typography variant="body2" color="text.secondary">
                  {t.status}: {statusLabel(editing.status)}
                </Typography>
                <Typography variant="body2" color="text.secondary">
                  {t.created}: {formatDateTime(toDate(editing.createdAt))}{editing.createdBy ? ` · ${editing.createdBy}` : ''}
                </Typography>
                <Typography variant="body2" color="text.secondary">
                  {t.secretChanged}: {formatDateTime(toDate(editing.secretChangedAt))}
                </Typography>
                {editing.revokedAt && (
                  <Typography variant="body2" color="text.secondary">
                    {t.revokedAt}: {formatDateTime(toDate(editing.revokedAt))}
                  </Typography>
                )}
              </Box>
              {/* Новый секрет и отзыв идут своими подтверждениями и форму не сохраняют. */}
              {!revoked && (
                <Stack direction="row" spacing={1}>
                  <Button size="small" variant="outlined" color="warning" startIcon={<ApiKeyIcon />}
                          onClick={() => setPendingSecret(editing)} disabled={editBusy}>
                    {t.newSecret}
                  </Button>
                  <Button size="small" variant="outlined" color="error" startIcon={<RevokeIcon />}
                          onClick={() => setPendingRevoke(editing)} disabled={editBusy}>
                    {t.revoke}
                  </Button>
                </Stack>
              )}
            </Stack>
          )}
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setEditing(null)} disabled={editBusy}>
            {revoked ? tObj.common.close : tObj.common.cancel}
          </Button>
          {!revoked && (
            <Button variant="contained" onClick={handleAskUpdate} disabled={editBusy}>{tObj.common.save}</Button>
          )}
        </DialogActions>
      </Dialog>

      <ConfirmDialog
        open={editConfirm !== null}
        title={<>{t.editConfirmTitle} {editing?.name}</>}
        question={t.editConfirmQuestion}
        confirmLabel={tObj.common.confirm}
        confirmColor="primary"
        busy={editBusy}
        onConfirm={handleUpdate}
        onCancel={() => setEditConfirm(null)}
      >
        <Box sx={{ mt: 2, p: 2, borderRadius: 1, border: '1px solid', borderColor: 'divider', bgcolor: 'action.hover' }}>
          <Stack spacing={1}>
            {(editConfirm ?? []).map(change => (
              <Typography key={change} variant="body2">{change}</Typography>
            ))}
          </Stack>
        </Box>
      </ConfirmDialog>

      <ConfirmDialog
        open={pendingSecret !== null}
        title={t.newSecretTitle}
        question={t.newSecretQuestion}
        confirmLabel={t.newSecret}
        confirmColor="warning"
        busy={actionBusy}
        onConfirm={handleNewSecret}
        onCancel={() => setPendingSecret(null)}
      >
        {pendingSecret && clientCard(pendingSecret)}
        <Alert severity="warning" sx={{ mt: 2 }}>{t.newSecretWarning}</Alert>
      </ConfirmDialog>

      <ConfirmDialog
        open={pendingRevoke !== null}
        title={t.revokeTitle}
        question={t.revokeQuestion}
        confirmLabel={t.revoke}
        busy={actionBusy}
        onConfirm={handleRevoke}
        onCancel={() => setPendingRevoke(null)}
      >
        {pendingRevoke && clientCard(pendingRevoke)}
        <Alert severity="warning" sx={{ mt: 2 }}>{t.revokeWarning}</Alert>
      </ConfirmDialog>
    </Box>
  );
};
