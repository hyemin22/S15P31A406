import { expect, test } from '@playwright/test'

// 화면 흐름의 E2E 예시입니다. PLAN.md의 주요 업무 흐름마다 이런 시나리오를 더합니다.
test('첫 화면을 열면 앱 제목이 보인다', async ({ page }) => {
  await page.goto('/')

  await expect(page.getByRole('heading', { level: 1, name: 'GSCode 앱' })).toBeVisible()
})
