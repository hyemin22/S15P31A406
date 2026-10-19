import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import vueDevTools from 'vite-plugin-vue-devtools'

// https://vite.dev/config/
export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, process.cwd(), 'LOCAL_TLS_')
  const authHttps = command === 'serve' && mode === 'https'
  return {
    plugins: [vue(), vueDevTools(), tailwindcss()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      // SSO 개발: npm run dev:https. 인증서가 없으면 HTTP로 대체하지 않고 실패합니다.
      host: 'localhost',
      port: 5173,
      strictPort: authHttps,
      https: authHttps
        ? {
            cert: readFileSync(
              env.LOCAL_TLS_CERT || new URL('../../.local-certs/localhost.pem', import.meta.url),
            ),
            key: readFileSync(
              env.LOCAL_TLS_KEY || new URL('../../.local-certs/localhost-key.pem', import.meta.url),
            ),
          }
        : undefined,
      proxy: {
        // 개발 서버의 /api 요청은 로컬 백엔드로 넘깁니다.
        '/api': 'http://localhost:8080',
      },
    },
  }
})
