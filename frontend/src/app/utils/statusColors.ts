import type { TransactionStatus } from '../types/transaction';
import type { EcomStatus } from '../types/ecom';

// light и contrastText — фон и текст чипа, light-dark() выбирает пару по действующей теме (color-scheme на <html>).
const colorSchemes = {
  success: {
    main: '#4caf50',
    light: 'light-dark(#e8f5e9, rgba(76,175,80,0.16))',
    dark: '#2e7d32',
    contrastText: 'light-dark(#1b5e20, #a5d6a7)'
  },
  warning: {
    main: '#ff9800',
    light: 'light-dark(#fff3e0, rgba(255,152,0,0.16))',
    dark: '#e65100',
    contrastText: 'light-dark(#e65100, #ffcc80)'
  },
  info: {
    main: '#2196f3',
    light: 'light-dark(#e3f2fd, rgba(33,150,243,0.16))',
    dark: '#1565c0',
    contrastText: 'light-dark(#0d47a1, #90caf9)'
  },
  purple: {
    main: '#9c27b0',
    light: 'light-dark(#f3e5f5, rgba(156,39,176,0.16))',
    dark: '#7b1fa2',
    contrastText: 'light-dark(#4a148c, #ce93d8)'
  },
  error: {
    main: '#f44336',
    light: 'light-dark(#ffebee, rgba(244,67,54,0.16))',
    dark: '#c62828',
    contrastText: 'light-dark(#b71c1c, #ef9a9a)'
  },
  /** Частичная оплата выписки (Р-78): деньги пришли, но не все — рядом с успехом, но не он. */
  teal: {
    main: '#009688',
    light: 'light-dark(#e0f2f1, rgba(0,150,136,0.16))',
    dark: '#00695c',
    contrastText: 'light-dark(#004d40, #80cbc4)'
  },
  /** Отмена в выписке (Р-75, Р-77): одобрено, но денег нет — не отказ и не «неизвестный статус». */
  slate: {
    main: '#607d8b',
    light: 'light-dark(#eceff1, rgba(96,125,139,0.16))',
    dark: '#455a64',
    contrastText: 'light-dark(#263238, #b0bec5)'
  },
  /** Статус, которого нет в словаре бэкенда: серый, чтобы его нельзя было спутать с реальным. */
  neutral: {
    main: '#9e9e9e',
    light: 'light-dark(#f5f5f5, rgba(158,158,158,0.16))',
    dark: '#616161',
    contrastText: 'light-dark(#424242, #e0e0e0)'
  }
};

export const getStatusColorScheme = (status: TransactionStatus | EcomStatus | null | undefined) => {
  switch (status) {
    case 'SUCCESS':
      return colorSchemes.success;
    case 'PARTIALLY_PAID':
      return colorSchemes.teal;
    case 'CANCELED':
      return colorSchemes.slate;
    case 'PENDING':
      return colorSchemes.warning;
    case 'AUTHORIZED':
      return colorSchemes.info;
    case 'REFUNDED':
    case 'PARTIALLY_REFUNDED':
      return colorSchemes.purple;
    case 'FAILED':
      return colorSchemes.error;
    default:
      return colorSchemes.neutral;
  }
};
