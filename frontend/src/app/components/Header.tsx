import React, { useState } from 'react';
import {
  AppBar,
  Toolbar,
  Typography,
  Box,
  IconButton,
  Avatar,
  Tooltip,
  Chip,
  Menu,
  MenuItem,
  Divider,
  ListItemIcon,
  Button,
} from '@mui/material';
import {
  Menu as MenuIcon,
  Logout as LogoutIcon,
  Language as LanguageIcon,
} from '@mui/icons-material';
import { useNavigate } from 'react-router';
import { useAuth } from '../context/AuthContext';
import { useLanguage } from '../context/LanguageContext';
import { ConfirmDialog } from './ConfirmDialog';
import type { Language } from '../i18n/translations';
import { roleLabel } from '../i18n/translations';
import { useCompanyName } from '../hooks/useCompanyName';
import markUrl from '../assets/millikart-mark.png';

interface HeaderProps {
  onMenuClick: () => void;
  onDesktopDrawerToggle: () => void;
}

export const Header: React.FC<HeaderProps> = ({ onMenuClick, onDesktopDrawerToggle }) => {
  const navigate = useNavigate();
  const { user, logout } = useAuth();
  const { language, setLanguage, tObj } = useLanguage();

  // Имени бэкенд не отдаёт, показываем email.
  const displayEmail = user?.email || '—';
  const avatarLetter = (user?.email || '?').charAt(0).toUpperCase();
  const displayRole = roleLabel(tObj, user?.role);
  // Администратор и аудитор работают со всеми компаниями, своей у них нет.
  const globalRole = user?.role === 'SYSTEM_ADMIN' || user?.role === 'AUDITOR';
  const { name: companyName } = useCompanyName(user?.companyId, !globalRole);

  const [accountAnchor, setAccountAnchor] = useState<null | HTMLElement>(null);
  const [logoutDialogOpen, setLogoutDialogOpen] = useState(false);

  const [langAnchor, setLangAnchor] = useState<null | HTMLElement>(null);

  const langLabels: Record<Language, string> = {
    en: 'English',
    az: 'Azərbaycan',
    ru: 'Русский',
  };

  return (
    <AppBar position="fixed" elevation={2} sx={{ zIndex: (theme) => theme.zIndex.drawer + 1 }}>
      <Toolbar>
        <IconButton color="inherit" edge="start" onClick={onMenuClick} sx={{ mr: 2, display: { md: 'none' } }}>
          <MenuIcon />
        </IconButton>
        <IconButton color="inherit" edge="start" onClick={onDesktopDrawerToggle} sx={{ mr: 2, display: { xs: 'none', md: 'block' } }}>
          <MenuIcon />
        </IconButton>

        {/* Логотип на синей шапке теряется, поэтому подложка белая. */}
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            bgcolor: 'common.white',
            borderRadius: 1,
            px: 0.75,
            py: 0.5,
            mr: 2,
          }}
        >
          <Box component="img" src={markUrl} alt="MilliKart" sx={{ display: 'block', height: 24, width: 'auto' }} />
        </Box>
        <Typography variant="h6" component="div" sx={{ flexGrow: 0, mr: 3 }}>
          {tObj.header.title}
        </Typography>

        {/* Компания и роль, у администратора и аудитора только роль. На узком экране — в меню. */}
        {user && (
          <Box
            sx={{
              display: { xs: 'none', sm: 'flex' },
              flexDirection: 'column',
              justifyContent: 'center',
              minWidth: 0,
              pl: 2,
              borderLeft: '1px solid rgba(255, 255, 255, 0.35)',
            }}
          >
            {companyName && (
              <Typography variant="body2" noWrap sx={{ fontWeight: 600, lineHeight: 1.3 }}>
                {companyName}
              </Typography>
            )}
            <Typography variant="caption" noWrap sx={{ opacity: 0.85, lineHeight: 1.3 }}>
              {displayRole}
            </Typography>
          </Box>
        )}

        <Box sx={{ flexGrow: 1 }} />

        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
          <Tooltip title={tObj.header.language}>
            <Button
              color="inherit"
              onClick={e => setLangAnchor(e.currentTarget)}
              startIcon={<LanguageIcon />}
              sx={{ textTransform: 'none', fontWeight: 600, px: 1.5 }}
            >
              {language.toUpperCase()}
            </Button>
          </Tooltip>

          <Tooltip title={tObj.header.profile}>
            <IconButton sx={{ ml: 0.5 }} onClick={e => setAccountAnchor(e.currentTarget)}>
              <Avatar sx={{ width: 36, height: 36, bgcolor: 'secondary.main', fontWeight: 700 }}>{avatarLetter}</Avatar>
            </IconButton>
          </Tooltip>
        </Box>
      </Toolbar>

      <Menu
        anchorEl={langAnchor}
        open={Boolean(langAnchor)}
        onClose={() => setLangAnchor(null)}
        transformOrigin={{ horizontal: 'right', vertical: 'top' }}
        anchorOrigin={{ horizontal: 'right', vertical: 'bottom' }}
        PaperProps={{
          elevation: 3,
          sx: { mt: 1.5, minWidth: 160 },
        }}
      >
        {(['en', 'az', 'ru'] as Language[]).map((lang) => (
          <MenuItem
            key={lang}
            selected={language === lang}
            onClick={() => {
              setLanguage(lang);
              setLangAnchor(null);
            }}
          >
            <Typography variant="body2" sx={{ fontWeight: language === lang ? 700 : 400 }}>
              {langLabels[lang]}
            </Typography>
          </MenuItem>
        ))}
      </Menu>

      <Menu
        anchorEl={accountAnchor}
        open={Boolean(accountAnchor)}
        onClose={() => setAccountAnchor(null)}
        onClick={() => setAccountAnchor(null)}
        transformOrigin={{ horizontal: 'right', vertical: 'top' }}
        anchorOrigin={{ horizontal: 'right', vertical: 'bottom' }}
        PaperProps={{
          elevation: 3,
          sx: { mt: 1.5, minWidth: 220, '& .MuiMenuItem-root': { px: 2, py: 1.5 } },
        }}
      >
        <Box sx={{ px: 2, py: 1.5 }}>
          <Typography variant="subtitle1" sx={{ fontWeight: 600, wordBreak: 'break-all' }}>{displayEmail}</Typography>
          {companyName && (
            <Typography variant="body2" color="text.secondary" sx={{ mt: 0.5 }}>{companyName}</Typography>
          )}
          <Chip label={displayRole} size="small" color="primary" sx={{ mt: 1, height: 20, fontSize: '0.65rem', fontWeight: 700 }} />
        </Box>
        <Divider />
        <MenuItem onClick={() => { setLogoutDialogOpen(true); }}>
          <ListItemIcon><LogoutIcon fontSize="small" /></ListItemIcon>
          {tObj.header.logout}
        </MenuItem>
      </Menu>

      {/* Выход через подтверждение, чтобы не выйти случайным Enter. */}
      <ConfirmDialog
        open={logoutDialogOpen}
        maxWidth="xs"
        title={tObj.header.logout}
        question={tObj.header.logoutQuestion}
        confirmLabel={tObj.header.logout}
        confirmColor="primary"
        confirmIcon={<LogoutIcon />}
        onConfirm={() => {
          setLogoutDialogOpen(false);
          // Сессия гаснет сразу, refresh-токен на сервере — следом.
          void logout();
          navigate('/login', { replace: true });
        }}
        onCancel={() => setLogoutDialogOpen(false)}
      />
    </AppBar>
  );
};
