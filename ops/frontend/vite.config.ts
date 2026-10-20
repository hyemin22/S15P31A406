import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import vueDevTools from 'vite-plugin-vue-devtools'

// 개발 서버는 Vite 기본 포트(5173)를 쓰고, /api 요청은 운영 관리 BE(8080)로 프록시합니다.
// OPS_API_TARGET은 .env(커밋 금지) 또는 OS 환경 변수로 바꿀 수 있습니다. 키 목록은 .env.example을 참고하세요.
const DEFAULT_OPS_API_TARGET = 'http://localhost:8080'

// https://vite.dev/config/
export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, process.cwd(), ['OPS_', 'LOCAL_TLS_'])
  const authHttps = command === 'serve' && mode === 'https'

  return {
    plugins: [vue(), vueDevTools(), tailwindcss()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      // SSO 개발: npm run dev:https. 인증서는 docs/wiki/03-conventions/auth-sso-development.md 참고.
      host: 'localhost',
      port: authHttps ? 5174 : 5173,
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
        '/api': {
          target: env.OPS_API_TARGET || DEFAULT_OPS_API_TARGET,
          changeOrigin: true,
          // 로컬 모드(백엔드에 JWT 공개키 없음)에서 요청한 회원을 정합니다. 브라우저 번들에는 들어가지 않습니다.
          headers: env.OPS_DEV_MEMBER_ID ? { 'X-Member-Id': env.OPS_DEV_MEMBER_ID } : undefined,
        },
      },
    },
  }
})
