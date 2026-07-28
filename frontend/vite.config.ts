import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_')
  const apiBaseUrl = process.env.VITE_API_BASE_URL || env.VITE_API_BASE_URL

  if (mode === 'production' && !apiBaseUrl?.trim()) {
    throw new Error('VITE_API_BASE_URL is required for production builds')
  }

  return {
    plugins: [react()],
  }
})
