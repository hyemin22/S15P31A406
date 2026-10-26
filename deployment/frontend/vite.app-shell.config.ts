import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath, URL } from 'node:url'

import { defineConfig, type HtmlTagDescriptor } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

// 앱 주소의 플랫폼 머리말(ADR 0024). 앱 주소에서 /_gscode/shell/ 아래로 제공하므로 앱의 /assets와 겹치지 않게 base를 둡니다.
// 배포 포털 빌드(dist) 안의 dist/_gscode/shell에 넣어 같은 이미지로 배포합니다.
// 로컬: npm run dev:app-shell(http://127.0.0.1:5176). 로컬 쿠버네티스의 정적 게이트웨이가 host.docker.internal:5176으로 프록시합니다.

/**
 * 탭 아이콘 태그입니다. 공통 파비콘(public/favicon.svg, 원본 docs/assets/brand)을 data: 주소로 문서에 넣습니다.
 * 브라우저는 아이콘 요청에 로그인 쿠키를 싣지 않을 때가 있어 앱 주소의 외부 인증(401)에 막히므로 따로 요청하지 않게 합니다.
 * 오류 화면 생성기(scripts/build-error-pages.mjs)와 같은 방식이고, 머리말 CSP는 img-src data:를 허용합니다.
 */
export function faviconTags(): HtmlTagDescriptor[] {
  // vitest가 new URL(..., import.meta.url)을 개발 서버 주소로 바꾸므로 파일 경로로 읽습니다.
  const svg = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'public', 'favicon.svg'))
  return [
    {
      tag: 'link',
      attrs: {
        rel: 'icon',
        type: 'image/svg+xml',
        href: 'data:image/svg+xml;base64,' + svg.toString('base64'),
      },
      injectTo: 'head',
    },
  ]
}

export default defineConfig(({ command }) => ({
  root: fileURLToPath(new URL('./src/app-shell', import.meta.url)),
  base: '/_gscode/shell/',
  // 파비콘은 문서에 data: 주소로 넣으므로(faviconTags) 따로 내보낼 정적 파일이 없습니다.
  publicDir: false,
  cacheDir: fileURLToPath(
    new URL(
      command === 'build'
        ? './node_modules/.vite-app-shell-build'
        : './node_modules/.vite-app-shell-dev',
      import.meta.url,
    ),
  ),
  plugins: [
    vue(),
    tailwindcss(),
    // 개발 서버와 빌드가 같은 훅으로 index.html에 아이콘 태그를 넣습니다.
    { name: 'gscode-app-shell-favicon', transformIndexHtml: () => faviconTags() },
  ],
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
