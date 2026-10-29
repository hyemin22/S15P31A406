// @vitest-environment node
import { readFileSync, readdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { JSDOM } from 'jsdom'
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest'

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

// x- 컴포넌트 공통 테스트 설정(test-setup.ts)이 테스트마다 document에서 전역 층을 지웁니다.
// 이 파일은 node 환경이라 빈 document를 잠시 둡니다(실제 화면은 아래 JSDOM 안에서 확인합니다).
beforeAll(() => vi.stubGlobal('document', { querySelectorAll: () => [] }))
afterAll(() => vi.unstubAllGlobals())

describe('배포되는 기획 선택 화면', () => {
  it('빌드 결과에 GSC X 토큰과 공통 버튼·체크박스·라디오·입력창의 스타일, Pretendard 폰트를 포함한다', () => {
    const css = asset('.css')
    expect(css).toContain('--x-color-bg-primary:')
    for (const selector of ['.x-button{', '.x-checkbox{', '.x-radio{', '.x-input{']) {
      expect(css).toContain(selector)
    }
    // dynamic-preview.ps1이 이 CSS에서 Pretendard @font-face를 뽑아 씁니다.
    expect(css).toMatch(/@font-face\{font-family:Pretendard Variable/)
    expect(css).toMatch(/url\([^)]*\.woff2\)/)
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
          expect(document.querySelectorAll('input[type="checkbox"]')).toHaveLength(3),
        )
        expect(document.querySelectorAll('input[type="checkbox"]:checked')).toHaveLength(1)
        for (const label of ['부서 비교', '핵심 수치']) {
          // 항목 카드(체크박스를 감싼 label)를 누릅니다.
          const checkbox = document.querySelector<HTMLInputElement>(`[aria-label="${label}"]`)
          checkbox!.closest('label')!.click()
        }
        await vi.waitFor(() =>
          expect(document.querySelectorAll('input[type="checkbox"]:checked')).toHaveLength(3),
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
