import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import RuleManagementView from '@/views/RuleManagementView.vue'
import { ApiError } from '@/api/client'
import type * as ruleApi from '@/api/rule'
import { getRuleOverview, type RuleOverview } from '@/api/rule'

vi.mock('@/api/rule', () => ({
  getRuleOverview: vi.fn<typeof ruleApi.getRuleOverview>(),
}))

const G01_SOURCE = '---\nid: G-01\ntitle: G-01 제목\n---\n\n## 규칙\n\n규칙 내용\n'

const OVERVIEW: RuleOverview = {
  uploaded: true,
  commitSha: '0123456789abcdef0123456789abcdef01234567',
  uploadedAt: '2026-11-03T10:00:00+09:00',
  rules: [
    {
      path: 'common/G-01.md',
      ruleId: 'G-01',
      ruleVersion: 2,
      title: 'G-01 제목',
      severity: 'BLOCK',
      appTypes: ['frontend', 'fullstack'],
      source: G01_SOURCE,
    },
    {
      path: 'backend/G-06.md',
      ruleId: 'G-06',
      ruleVersion: 1,
      title: 'G-06 제목',
      severity: 'WARN',
      appTypes: ['fullstack'],
      source: '---\nid: G-06\n---\n',
    },
  ],
}

async function mountView() {
  const wrapper = mount(RuleManagementView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

function buttonByLabel(label: string) {
  const button = document.body.querySelector<HTMLButtonElement>(`button[aria-label="${label}"]`)
  if (!button) throw new Error(`「${label}」 버튼이 없습니다`)
  return button
}

describe('RuleManagementView', () => {
  beforeEach(() => {
    vi.mocked(getRuleOverview).mockReset()
    document.body.innerHTML = ''
  })

  it('지금 배포된 규칙과 올린 커밋·시각을 보여 주고 고치는 버튼은 없다', async () => {
    vi.mocked(getRuleOverview).mockResolvedValue(OVERVIEW)
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('01234567')
    expect(wrapper.text()).toContain('development-guardrail/policies')
    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('G-01')
    expect(rows[0]!.text()).toContain('common/G-01.md')
    expect(rows[0]!.text()).toContain('차단')
    expect(rows[1]!.text()).toContain('경고')
    for (const text of ['발행', '롤백', '초안', '새 규칙', '삭제']) {
      expect(wrapper.findAll('button').some((button) => button.text().includes(text))).toBe(false)
    }
    wrapper.unmount()
  })

  it('규칙 표는 칸 선이 보이는 그리드 표다', async () => {
    vi.mocked(getRuleOverview).mockResolvedValue(OVERVIEW)
    const wrapper = await mountView()

    expect(wrapper.find('.x-table--grid').exists()).toBe(true)
    wrapper.unmount()
  })

  it('원문 아이콘 버튼은 규칙 파일 원문을 보여 준다', async () => {
    vi.mocked(getRuleOverview).mockResolvedValue(OVERVIEW)
    const wrapper = await mountView()

    buttonByLabel('G-01 원문 보기').click()
    await flushPromises()
    expect(document.body.querySelector('pre')?.textContent).toBe(G01_SOURCE)
    expect(document.body.textContent).toContain(
      'version 2 · BLOCK · frontend, fullstack · common/G-01.md',
    )
    wrapper.unmount()
  })

  it('아직 올린 규칙이 없으면 안내만 보여 준다', async () => {
    vi.mocked(getRuleOverview).mockResolvedValue({
      uploaded: false,
      commitSha: null,
      uploadedAt: null,
      rules: [],
    })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('아직 올라간 규칙이 없습니다')
    expect(wrapper.find('table').exists()).toBe(false)
    wrapper.unmount()
  })

  it('불러오지 못하면 오류를 알린다', async () => {
    vi.mocked(getRuleOverview).mockRejectedValue(
      new ApiError(502, 'ERR-COMMON-07', '외부 시스템 호출에 실패했습니다.'),
    )
    const wrapper = await mountView()

    expect(wrapper.find('[role="alert"]').text()).not.toBe('')
    expect(wrapper.find('table').exists()).toBe(false)
    wrapper.unmount()
  })
})
