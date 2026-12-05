import { createRoot } from 'react-dom/client';
import App from './app/App.tsx';

// Стили только через MUI, Tailwind и shadcn не возвращать.
createRoot(document.getElementById('root')!).render(<App />);
