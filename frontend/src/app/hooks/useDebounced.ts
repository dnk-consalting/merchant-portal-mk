import { useEffect, useState } from 'react';

/** Ждём паузу в наборе, чтобы не слать запрос на каждую букву. Устаревшие ответы отменяет сама страница. */
export function useDebounced<T>(value: T, delayMs = 300): T {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delayMs);
    return () => clearTimeout(timer);
  }, [value, delayMs]);
  return debounced;
}
