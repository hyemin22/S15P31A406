import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv } from 'vite'

// 인증 서버의 허용 출처·콜백과 맞추려고 HTTPS 5175 포트를 고정합니다. 인증서가 없거나 포트가 사용 중이면 실패합니다.
// 단위 테스트(vitest, mode=test)는 개발 서버를 띄우지 않으므로 인증서를 읽지 않습니다.
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'LOCAL_TLS_')
  return {
    server: {
      host: 'localhost',
      port: 5175,
      strictPort: true,
      https:
        mode === 'test'
          ? undefined
          : {
              cert: readFileSync(
                env.LOCAL_TLS_CERT || new URL('../../.local-certs/localhost.pem', import.meta.url),
              ),
              key: readFileSync(
                env.LOCAL_TLS_KEY || new URL('../../.local-certs/localhost-key.pem', import.meta.url),
              ),
            },
    },
  }
})
