import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import path from 'path'
import { readFileSync } from 'fs'

const { version } = JSON.parse(readFileSync(path.resolve(__dirname, 'package.json'), 'utf-8')) as { version: string }

export default defineConfig({
  plugins: [react()],
  define: {
    __APP_VERSION__: JSON.stringify(version),
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
      // Документация для мерчантов лежит вне frontend/, страница берёт её текстом при сборке.
      '@docs': path.resolve(__dirname, '../project_docs/public'),
    },
  },
  server: {
    port: 3000,
    // Список заменяет умолчание Vite, поэтому корень фронтенда назван явно.
    fs: {
      allow: [__dirname, path.resolve(__dirname, '../project_docs/public')],
    },
    proxy: {
      '/api/v1/auth': {
        target: 'http://localhost:8081',
        changeOrigin: true,
      },
      '/api/v1/users': {
        target: 'http://localhost:8081',
        changeOrigin: true,
      },
      '/api/v1/api-clients': {
        target: 'http://localhost:8081',
        changeOrigin: true,
      },
      '/api/v1/companies': {
        target: 'http://localhost:8082',
        changeOrigin: true,
      },
      '/api/v1/terminals': {
        target: 'http://localhost:8082',
        changeOrigin: true,
      },
      '/api/v1/audit-logs': {
        target: 'http://localhost:8082',
        changeOrigin: true,
      },
      // Путь не /transactions/summary: сервер принял бы summary за id операции.
      '/api/v1/dashboard': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
      '/api/v1/payment-links': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
      '/api/v1/transactions': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
      // Кнопка «Тест» идёт в pbl, а не в directory: directory к провайдеру не ходит.
      '/api/v1/acquiring': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
      '/api/v1/ecom': {
        target: 'http://localhost:8083',
        changeOrigin: true,
      },
    },
  },
})
