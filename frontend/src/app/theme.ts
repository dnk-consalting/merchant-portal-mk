import { createTheme, useColorScheme } from '@mui/material/styles';
import type { PaletteOptions } from '@mui/material/styles';

// Выбор пользователя («Авто», светлая, тёмная) хранит сам MUI под этим ключом; «Авто» — по теме системы.
export const COLOR_MODE_STORAGE_KEY = 'mp_color_mode';

export type ColorModeChoice = 'system' | 'light' | 'dark';

const lightPalette: PaletteOptions = {
  primary: { main: '#1976d2', light: '#42a5f5', dark: '#1565c0' },
  secondary: { main: '#dc004e', light: '#e33371', dark: '#9a0036' },
  success: { main: '#4caf50' },
  warning: { main: '#ff9800' },
  error: { main: '#f44336' },
  info: { main: '#03a9f4' },
  background: { default: '#f5f5f5', paper: '#ffffff' },
};

const darkPalette: PaletteOptions = {
  primary: { main: '#90caf9', light: '#e3f2fd', dark: '#64b5f6' },
  secondary: { main: '#f48fb1', light: '#f8bbd0', dark: '#ec407a' },
  background: { default: '#121212', paper: '#1e1e1e' },
};

// Цвета экранов — только из темы: литерал вроде rgba(0,0,0,0.02) на тёмном фоне пропадает. Где нужен цвет
// вне sx (SVG графиков), — через useChartColors.
export const theme = createTheme({
  cssVariables: { colorSchemeSelector: 'class' },
  colorSchemes: {
    light: { palette: lightPalette },
    dark: { palette: darkPalette },
  },
  typography: {
    fontFamily: '"Roboto", "Helvetica", "Arial", sans-serif',
    h4: { fontWeight: 600 },
    h6: { fontWeight: 500 },
  },
  shape: { borderRadius: 8 },
  components: {
    MuiButton: { styleOverrides: { root: { textTransform: 'none', fontWeight: 500 } } },
    MuiChip: { styleOverrides: { root: { fontWeight: 500 } } },
  },
});

// Действующая схема: «Авто» раскрывается в тему системы. До монтирования mode пуст — считаем светлой.
export function useIsDarkMode(): boolean {
  const { mode, systemMode } = useColorScheme();
  return (mode === 'system' ? systemMode : mode) === 'dark';
}

// Готовые палитры обеих схем — для мест вне sx; считаются один раз.
const lightResolved = createTheme({ palette: { mode: 'light', ...lightPalette } }).palette;
const darkResolved = createTheme({ palette: { mode: 'dark', ...darkPalette } }).palette;

// Атрибуты SVG recharts не понимают CSS-переменных темы — им нужны готовые значения действующей схемы.
export function useChartColors() {
  const palette = useIsDarkMode() ? darkResolved : lightResolved;
  return {
    grid: palette.divider,
    axis: palette.text.secondary,
    line: palette.primary.main,
    tooltip: {
      contentStyle: { backgroundColor: palette.background.paper, borderColor: palette.divider, color: palette.text.primary },
      labelStyle: { color: palette.text.primary },
      itemStyle: { color: palette.text.primary },
    },
  };
}
