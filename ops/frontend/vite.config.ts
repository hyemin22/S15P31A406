import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import vueDevTools from 'vite-plugin-vue-devtools'

// 개발 서버는 Vite 기본 포트(5173)를 쓰고, /api 요청은 운영 관리 BE(8080)로 프록시합니다.
const OPS_API_TARGET = process.env.OPS_API_TARGET ?? 'http://localhost:8080'

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue(), vueDevTools(), tailwindcss()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    proxy: {
      '/api': {
        target: OPS_API_TARGET,
        changeOrigin: true,
      },
    },
  },
})
