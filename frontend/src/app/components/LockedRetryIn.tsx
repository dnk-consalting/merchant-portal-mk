import React from 'react';
import { Typography } from '@mui/material';
import { useLanguage } from '../context/LanguageContext';

// Остаток блокировки учётки (Р-145) — отдельной строкой под переведённой фразой: подстановок словарь не умеет.
export const LockedRetryIn: React.FC<{ minutes: number | null }> = ({ minutes }) => {
  const { tObj } = useLanguage();
  if (minutes === null) return null;
  return (
    <Typography variant="body2" sx={{ mt: 0.5, fontWeight: 700 }}>
      {tObj.auth.lockedRetryIn}: {minutes} {tObj.auth.minutesShort}
    </Typography>
  );
};
