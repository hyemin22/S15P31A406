import { fileURLToPath, URL } from 'node:url'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import vueDevTools from 'vite-plugin-vue-devtools'

// 개발 서버는 Vite 기본 포트(5173)를 쓰고, /api 요청은 운영 관리 BE(8080)로 프록시합니다.
// OPS_API_TARGET은 .env(커밋 금지) 또는 OS 환경 변수로 바꿀 수 있습니다. 키 목록은 .env.example을 참고하세요.
const DEFAULT_OPS_API_TARGET = 'http://localhost:8080'

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'OPS_')

  return {
    plugins: [vue(), vueDevTools(), tailwindcss()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      proxy: {
        '/api': {
          target: env.OPS_API_TARGET || DEFAULT_OPS_API_TARGET,
          changeOrigin: true,
        },
      },
    },
  }
})
