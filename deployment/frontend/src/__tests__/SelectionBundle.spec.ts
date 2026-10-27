// @vitest-environment node
import { readFileSync, readdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { JSDOM } from 'jsdom'
import { describe, expect, it, vi } from 'vitest'

const assets = fileURLToPath(
  new URL(
    '../../../../development-guardrail/plugins/gscode/skills/gscode-plan/assets/selection-ui/assets/',
    import.meta.url,
  ),
)
function asset(extension: string) {
  const file = readdirSync(assets).find((name) => name.endsWith(extension))
  if (!file) throw new Error(`Missing selection asset: ${extension}`)
  return readFileSync(assets + file, 'utf8')
}

describe('배포되는 기획 선택 화면', () => {
  it('빌드 결과에 공통 버튼·체크박스·입력창의 스타일을 포함한다', () => {
    const css = asset('.css')
    for (const selector of ['.h-10{', '.cursor-pointer{', '.relative{', '.rounded-lg{']) {
      expect(css).toContain(selector)
    }
    expect(css).toContain('pointer-events:none')
    expect(css).toContain('data-checked')
  })

  it.each([{ exclusive: [] }, { exclusive: null }, { exclusive: {} }])(
    '배타 목록 $exclusive 응답에서도 배포 JS가 복수 체크를 유지하고 한 번 저장한다',
    async ({ exclusive }) => {
      const page = new JSDOM('<div id="app"></div>', {
        url: 'http://127.0.0.1:12345/test-session/',
        runScripts: 'outside-only',
      })
      const fetch = vi
        .fn<typeof globalThis.fetch>()
        .mockResolvedValueOnce(
          new Response(
            JSON.stringify({
              title: '어떤 화면이 필요할까요?',
              explain: '필요한 기능을 골라 주세요.',
              multiSelect: true,
              options: [
                { value: 'trend', label: '월별 추이', description: '추이 그래프' },
                { value: 'departments', label: '부서 비교', description: '비교 그래프' },
                { value: 'kpi', label: '핵심 수치', description: '요약 카드' },
              ],
              exclusive,
              selected: ['trend'],
              custom: '',
              allowCustom: true,
            }),
          ),
        )
        .mockResolvedValueOnce(new Response())
      page.window.fetch = fetch
      try {
        page.window.eval(asset('.js'))
        const document = page.window.document
        await vi.waitFor(() =>
          expect(document.querySelectorAll('[role="checkbox"]')).toHaveLength(3),
        )
        expect(document.querySelectorAll('[aria-checked="true"]')).toHaveLength(1)
        for (const label of ['부서 비교', '핵심 수치']) {
          const checkbox = document.querySelector<HTMLButtonElement>(`[aria-label="${label}"]`)
          document.querySelector<HTMLLabelElement>(`label[for="${checkbox!.id}"]`)!.click()
        }
        await vi.waitFor(() =>
          expect(document.querySelectorAll('[aria-checked="true"]')).toHaveLength(3),
        )
        expect(fetch).toHaveBeenCalledTimes(1)
        document.querySelector<HTMLButtonElement>('button[type="submit"]')!.click()
        await vi.waitFor(() => expect(document.body.textContent).toContain('선택을 저장했어요'))
        expect(fetch).toHaveBeenCalledTimes(2)
        expect(JSON.parse(String(fetch.mock.calls[1]![1]!.body))).toEqual({
          selected: ['trend', 'departments', 'kpi'],
          custom: '',
        })
      } finally {
        page.window.close()
      }
    },
  )
})
