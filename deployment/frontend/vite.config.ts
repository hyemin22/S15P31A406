import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv, type Plugin, type UserConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'

// 개발 서버에서 실제 인증 오류 응답의 정적 HTML을 확인합니다. 운영 빌드에는 경로를 만들지 않습니다.
function errorPagePreview(): Plugin {
  return {
    name: 'gscode-error-page-preview',
    configureServer(server) {
      server.middlewares.use('/__error-pages', (request, response, next) => {
        const match = request.url?.match(
          /^\/(400|401|403|404|409|429|500|502|503|504)\/?(?:\?.*)?$/,
        )
        if (!match) return next()
        try {
          const directory = new URL('../../auth/src/main/resources/app-errors/', import.meta.url)
          const css = readFileSync(new URL('error.css', directory), 'utf8')
          const page = readFileSync(new URL(match[1] + '.html', directory), 'utf8')
          response.statusCode = Number(match[1])
          response.setHeader('Content-Type', 'text/html;charset=UTF-8')
          response.setHeader('Cache-Control', 'no-store')
          response.setHeader('Referrer-Policy', 'no-referrer')
          response.setHeader(
            'Content-Security-Policy',
            "default-src 'none'; style-src 'unsafe-inline'; font-src data:; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
          )
          response.end(
            page.replace('__GSCODE_ERROR_CSS__', css).replaceAll('__GSCODE_HOME_URL__', '/'),
          )
        } catch (error) {
          next(error)
        }
      })
    },
  }
}

// 운영 연결 모드(npm run dev:prod, S15P31A406-502): 운영 백엔드와 운영 로그인을 그대로 씁니다. 저장 · 삭제가 운영 데이터를 바꿉니다.
// hosts 파일의 local.gscode.co.kr(127.0.0.1)로 열어 auth.gscode.co.kr과 같은 사이트가 되므로 운영 로그인 쿠키가 그대로 갑니다.
// 운영 인증 서버는 이 주소의 5173(포털) · 5174(운영 관리)만 받습니다(platform-apps global.localDevOrigins). 절차는 .claude/skills/local-prod-frontend.
const PROD_LOCAL_HOST = 'local.gscode.co.kr'
const PROD_PORTAL = 'https://gscode.co.kr'

// https://vite.dev/config/
export default defineConfig(({ mode, command }): UserConfig => {
  const env = loadEnv(mode, process.cwd(), ['LOCAL_TLS_', 'OPS_', 'VITE_'])
  const prodBackend = command === 'serve' && mode === 'prod'
  if (prodBackend) {
    return {
      cacheDir: fileURLToPath(new URL('./node_modules/.vite-dev', import.meta.url)),
      plugins: [vue(), vueDevTools()],
      resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
      define: {
        'import.meta.env.VITE_AUTH_BASE_URL': JSON.stringify('https://auth.gscode.co.kr'),
        'import.meta.env.VITE_OPS_URL': JSON.stringify(`https://${PROD_LOCAL_HOST}:5174`),
      },
      server: {
        host: '127.0.0.1',
        port: 5173,
        strictPort: true,
        allowedHosts: [PROD_LOCAL_HOST],
        https: {
          cert: readFileSync(new URL('../../.local-certs/local-gscode.pem', import.meta.url)),
          key: readFileSync(new URL('../../.local-certs/local-gscode-key.pem', import.meta.url)),
        },
        proxy: {
          // 운영 Gateway가 /api를 배포 백엔드(알림은 운영 관리 백엔드)로 나눕니다. 운영 백엔드는 운영 출처만 받으므로 Origin을 바꿉니다.
          '/api': {
            target: PROD_PORTAL,
            changeOrigin: true,
            configure: (proxy) => {
              proxy.on('proxyReq', (request) => {
                if (request.getHeader('origin')) request.setHeader('origin', PROD_PORTAL)
                request.removeHeader('referer')
              })
            },
          },
        },
      },
    }
  }
  const authHttps = command === 'serve' && mode === 'https'
  return {
    // 실행 중인 개발 서버의 의존성 캐시를 빌드·테스트 작업이 덮어쓰지 않게 분리합니다.
    cacheDir: fileURLToPath(
      new URL(
        command === 'build'
          ? './node_modules/.vite-build'
          : mode === 'test'
            ? './node_modules/.vite-test'
            : './node_modules/.vite-dev',
        import.meta.url,
      ),
    ),
    plugins: [vue(), vueDevTools(), errorPagePreview()],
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
          'import.meta.env.VITE_OPS_URL': JSON.stringify(
            env.VITE_OPS_URL || 'https://admin.gscode.localhost:5174',
          ),
        }
      : {},
    server: {
      // SSO 개발: npm run dev:https. 인증서가 없으면 HTTP로 대체하지 않고 실패합니다.
      host: '127.0.0.1',
      port: 5173,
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
      proxy: {
        // 내 알림은 운영 관리 백엔드가 가집니다. 운영은 Gateway가 같은 경로를 ops-backend로 넘깁니다(S15P31A406-266).
        // 더 긴 경로를 먼저 둡니다. OPS_API_TARGET은 .env 또는 OS 환경 변수로 바꿀 수 있습니다.
        '/api/v1/notifications': env.OPS_API_TARGET || 'http://localhost:18081',
        // 개발 서버의 /api 요청은 로컬 백엔드로 넘깁니다.
        '/api': 'http://localhost:8080',
      },
    },
  }
})
