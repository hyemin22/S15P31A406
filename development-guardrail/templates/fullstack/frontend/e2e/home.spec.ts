import { expect, test } from '@playwright/test'

// 화면 흐름의 E2E 예시입니다. PLAN.md의 주요 업무 흐름마다 이런 시나리오를 더합니다.
// 백엔드는 띄우지 않고, 화면이 부르는 API의 응답을 page.route로 정합니다. 실제 저장은 확인용 주소에서 확인합니다.
test('샘플 목록을 불러오면 표에 보여 준다', async ({ page }) => {
  await page.route('**/api/v1/samples', (route) =>
    route.fulfill({
      json: { data: [{ sampleId: 1, name: '샘플 A', description: '첫 번째 샘플' }] },
    }),
  )

  await page.goto('/')

  const table = page.getByRole('table', { name: '샘플 목록' })
  await expect(table).toContainText('샘플 A')
  await expect(table).toContainText('첫 번째 샘플')
})

test('목록을 불러오지 못하면 안내 문구를 보여 준다', async ({ page }) => {
  await page.route('**/api/v1/samples', (route) => route.fulfill({ status: 500 }))

  await page.goto('/')

  await expect(page.getByRole('alert')).toContainText('샘플 데이터를 불러오지 못했습니다')
})
