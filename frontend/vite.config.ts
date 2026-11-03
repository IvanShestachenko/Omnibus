import { defineConfig, loadEnv, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import { heroPreloadScript } from './src/components/common/ParallaxBanner/heroPoster'

// Starts the hero still frame downloading while the JavaScript is still loading. See heroPoster.ts.
function preloadHeroPoster(): Plugin {
  return {
    name: 'omnibus-preload-hero-poster',
    transformIndexHtml() {
      return [{ tag: 'script', children: heroPreloadScript(), injectTo: 'head' }]
    },
  }
}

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
    plugins: [react(), preloadHeroPoster()],
    server: usePolling ? { watch: { usePolling: true, interval: 300 } } : {},
  }
})
