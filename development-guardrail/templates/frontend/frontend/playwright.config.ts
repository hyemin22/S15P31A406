import { defineConfig, devices } from '@playwright/test'

// E2E 테스트: 빌드한 화면(dist)을 vite preview로 띄워 실제 브라우저로 업무 흐름을 확인합니다.
// 먼저 `npx vite build`로 빌드한 뒤 `npx playwright test`로 실행합니다. 백엔드·DB는 띄우지 않고, API 응답은 테스트에서 page.route로 정합니다.
// 브라우저는 PC에 설치된 Edge를 쓰고(따로 내려받지 않음), 배포 검사(CI)는 Playwright 이미지에 든 Chromium을 씁니다.
// @playwright/test 버전은 배포 검사의 Playwright 이미지와 같아야 하므로 바꾸지 않습니다.
const PORT = 4173
const BASE_URL = `http://127.0.0.1:${PORT}`
const isCI = Boolean(process.env.CI)

export default defineConfig({
  testDir: './e2e',
  forbidOnly: isCI,
  use: {
    baseURL: BASE_URL,
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'], channel: isCI ? undefined : 'msedge' },
    },
  ],
  webServer: {
    command: `npx --no-install vite preview --host 127.0.0.1 --port ${PORT} --strictPort`,
    url: BASE_URL,
    reuseExistingServer: !isCI,
  },
})
