import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'

// 개발 서버는 Vite 기본 포트(5173)를 쓰고, /api 요청은 운영 관리 BE(8080)로 프록시합니다.
// OPS_API_TARGET은 .env(커밋 금지) 또는 OS 환경 변수로 바꿀 수 있습니다. 키 목록은 .env.example을 참고하세요.
const DEFAULT_OPS_API_TARGET = 'http://localhost:8080'
// 앱 관리(PROJ-11, 서비스 상세의 앱 DB SQL-02·ADB-03 포함)·데이터 소스(DS-01~05)·템플릿 관리(TMPL-04·05, S15P31A406-358)는 배포 플랫폼 백엔드의 API입니다. 운영은 Gateway가 운영 관리 주소의 같은 경로를
// 배포 플랫폼 백엔드로 보내므로(S15P31A406-306), 개발 서버도 이 경로만 배포 플랫폼 백엔드(로컬 통합 테스트 8080)로 넘깁니다.
const DEFAULT_DEPLOYMENT_API_TARGET = 'http://localhost:8080'
const DEPLOYMENT_API_PATHS = [
  '/api/v1/admin/projects',
  '/api/v1/admin/data-sources',
  '/api/v1/data-sources',
  '/api/v1/admin/templates',
]

// 운영 연결 모드(npm run dev:prod, S15P31A406-502): 운영 백엔드와 운영 로그인을 그대로 씁니다. 저장 · 삭제가 운영 데이터를 바꿉니다.
// hosts 파일의 local.gscode.co.kr(127.0.0.1)로 열어 auth.gscode.co.kr과 같은 사이트가 되므로 운영 로그인 쿠키가 그대로 갑니다.
// 운영 인증 서버는 이 주소의 5173(포털) · 5174(운영 관리)만 받습니다(platform-apps global.localDevOrigins). 절차는 .claude/skills/local-prod-frontend.
const PROD_LOCAL_HOST = 'local.gscode.co.kr'
const PROD_ADMIN = 'https://admin.gscode.co.kr'

// https://vite.dev/config/
export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, process.cwd(), ['OPS_', 'LOCAL_TLS_', 'VITE_'])
  if (command === 'serve' && mode === 'prod') {
    return {
      plugins: [vue(), vueDevTools()],
      resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
      define: {
        'import.meta.env.VITE_AUTH_BASE_URL': JSON.stringify('https://auth.gscode.co.kr'),
        'import.meta.env.VITE_PORTAL_URL': JSON.stringify(`https://${PROD_LOCAL_HOST}:5173`),
      },
      server: {
        host: '127.0.0.1',
        port: 5174,
        strictPort: true,
        allowedHosts: [PROD_LOCAL_HOST],
        https: {
          cert: readFileSync(new URL('../../.local-certs/local-gscode.pem', import.meta.url)),
          key: readFileSync(new URL('../../.local-certs/local-gscode-key.pem', import.meta.url)),
        },
        proxy: {
          // 운영 Gateway가 /api를 운영 관리 백엔드(배포 플랫폼 경로는 배포 백엔드)로 나눕니다.
          // 운영 백엔드는 운영 출처만 받으므로 Origin을 바꿉니다.
          '/api': {
            target: PROD_ADMIN,
            changeOrigin: true,
            configure: (proxy) => {
              proxy.on('proxyReq', (request) => {
                if (request.getHeader('origin')) request.setHeader('origin', PROD_ADMIN)
                request.removeHeader('referer')
              })
            },
          },
        },
      },
    }
  }
  const authHttps = command === 'serve' && mode === 'https'
  // 로컬 모드(백엔드에 JWT 공개키 없음)에서 요청한 회원을 정합니다. 브라우저 번들에는 들어가지 않습니다.
  // 배포 플랫폼 백엔드의 local 프로필도 같은 X-Member-Id 헤더를 씁니다.
  const devMemberHeader = env.OPS_DEV_MEMBER_ID
    ? { 'X-Member-Id': env.OPS_DEV_MEMBER_ID }
    : undefined

  return {
    plugins: [vue(), vueDevTools()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    // HTTPS 통합 개발의 공개 주소는 운영과 같은 도메인 구조를 사용합니다.
    define: authHttps
      ? {
          'import.meta.env.VITE_AUTH_BASE_URL': JSON.stringify(
            env.VITE_AUTH_BASE_URL || 'https://auth.gscode.localhost',
          ),
          'import.meta.env.VITE_PORTAL_URL': JSON.stringify(
            env.VITE_PORTAL_URL || 'https://gscode.localhost:5173',
          ),
        }
      : {},
    server: {
      // SSO 개발: npm run dev:https. 인증서는 docs/wiki/03-conventions/auth-sso-development.md 참고.
      host: '127.0.0.1',
      port: authHttps ? 5174 : 5173,
      strictPort: authHttps,
      https: authHttps
        ? {
            cert: readFileSync(
              env.LOCAL_TLS_CERT ||
                new URL('../../.local-certs/gscode-localhost.pem', import.meta.url),
            ),
            key: readFileSync(
              env.LOCAL_TLS_KEY ||
                new URL('../../.local-certs/gscode-localhost-key.pem', import.meta.url),
            ),
          }
        : undefined,
      // 더 긴 경로(배포 플랫폼 API)를 /api보다 먼저 둡니다.
      proxy: {
        ...Object.fromEntries(
          DEPLOYMENT_API_PATHS.map((path) => [
            path,
            {
              target: env.OPS_DEPLOYMENT_API_TARGET || DEFAULT_DEPLOYMENT_API_TARGET,
              changeOrigin: true,
              headers: devMemberHeader,
            },
          ]),
        ),
        '/api': {
          target:
            env.OPS_API_TARGET || (authHttps ? 'http://localhost:18081' : DEFAULT_OPS_API_TARGET),
          changeOrigin: true,
          headers: devMemberHeader,
        },
      },
    },
  }
})
