import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_')
  const apiBaseUrl = process.env.VITE_API_BASE_URL || env.VITE_API_BASE_URL

  if (mode === 'production' && !apiBaseUrl?.trim()) {
    throw new Error('VITE_API_BASE_URL is required for production builds')
  }

  // Bind-mounted sources inside a container get no inotify events from the Windows/macOS host,
  // so hot reload only works if the watcher polls instead.
  const usePolling = (process.env.VITE_USE_POLLING || env.VITE_USE_POLLING) === 'true'

  return {
    plugins: [react()],
    server: usePolling ? { watch: { usePolling: true, interval: 300 } } : {},
  }
})
