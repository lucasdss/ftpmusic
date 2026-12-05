import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  base: '/party/',
  build: {
    outDir: 'dist',
    assetsDir: 'assets',
    emptyOutDir: true,
  },
  server: {
    port: 5173,
    proxy: {
      '/rest': 'http://127.0.0.1:8080',
    },
  },
  test: {
    // Accidental tsc emit of src/*.js must not double-run suites.
    include: ['src/**/*.test.ts'],
  },
})
