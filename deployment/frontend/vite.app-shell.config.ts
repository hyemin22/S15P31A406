import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

// 앱 주소의 플랫폼 머리말(ADR 0024). 앱 주소에서 /_gscode/shell/ 아래로 제공하므로 앱의 /assets와 겹치지 않게 base를 둡니다.
// 배포 포털 빌드(dist) 안의 dist/_gscode/shell에 넣어 같은 이미지로 배포합니다.
// 로컬: npm run dev:app-shell(http://127.0.0.1:5176). 로컬 쿠버네티스의 정적 게이트웨이가 host.docker.internal:5176으로 프록시합니다.
export default defineConfig(({ command }) => ({
  root: fileURLToPath(new URL('./src/app-shell', import.meta.url)),
  base: '/_gscode/shell/',
  // 공통 파비콘(public/favicon.*, 원본 docs/assets/brand)을 함께 넣습니다.
  publicDir: fileURLToPath(new URL('./public', import.meta.url)),
  cacheDir: fileURLToPath(
    new URL(
      command === 'build'
        ? './node_modules/.vite-app-shell-build'
        : './node_modules/.vite-app-shell-dev',
      import.meta.url,
    ),
  ),
  plugins: [vue(), tailwindcss()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  build: {
    outDir: fileURLToPath(new URL('./dist/_gscode/shell', import.meta.url)),
    emptyOutDir: true,
  },
  server: {
    // 정적 게이트웨이가 Host: host.docker.internal:5176으로 부릅니다. 앱 주소 쪽에서 화면이 바뀌면 새로고침합니다.
    host: '127.0.0.1',
    port: 5176,
    strictPort: true,
    allowedHosts: ['host.docker.internal'],
    hmr: false,
  },
}))
