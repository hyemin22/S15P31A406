import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import RuleManagementView from '@/views/RuleManagementView.vue'
import { ApiError } from '@/api/client'
import type * as ruleApi from '@/api/rule'
import {
  activateRuleVersion,
  getRuleBundle,
  getRuleOverview,
  previewRuleDraft,
  publishRuleDraft,
  type RuleBundle,
  type RuleOverview,
  type RulePreview,
} from '@/api/rule'

vi.mock('@/api/rule', () => ({
  getRuleOverview: vi.fn<typeof ruleApi.getRuleOverview>(),
  getRuleBundle: vi.fn<typeof ruleApi.getRuleBundle>(),
  previewRuleDraft: vi.fn<typeof ruleApi.previewRuleDraft>(),
  publishRuleDraft: vi.fn<typeof ruleApi.publishRuleDraft>(),
  activateRuleVersion: vi.fn<typeof ruleApi.activateRuleVersion>(),
}))

function source(id: string, version = 1) {
  return [
    '---',
    `id: ${id}`,
    `title: ${id} 제목`,
    `version: ${version}`,
    'severity: BLOCK',
    'app_types: [frontend, fullstack]',
    `summary: ${id} 요약`,
    'auto_fix_allowed: false',
    '---',
    '',
    ...['규칙', '이유', '지키는 예시', '어기는 예시', '고치는 방법'].flatMap((name) => [
      `## ${name}`,
      '',
      `${name} 내용`,
      '',
    ]),
  ].join('\n')
}

const OVERVIEW: RuleOverview = {
  currentVersion: 'policy-v1.1',
  checkRefs: ['policy-v1.0'],
  versions: [
    {
      policySetVersion: 'policy-v1.1',
      checkRef: 'policy-v1.0',
      basedOn: 'policy-v1.0',
      publishedAt: '2026-10-27T10:00:00+09:00',
      publishedBy: { memberId: 1, name: '관리자' },
      ruleCount: 2,
      current: true,
    },
    {
      policySetVersion: 'policy-v1.0',
      checkRef: 'policy-v1.0',
      basedOn: null,
      publishedAt: null,
      publishedBy: null,
      ruleCount: 2,
      current: false,
    },
  ],
}

const BUNDLE: RuleBundle = {
  policySetVersion: 'policy-v1.1',
  checkRef: 'policy-v1.0',
  basedOn: 'policy-v1.0',
  publishedAt: '2026-10-27T10:00:00+09:00',
  publishedBy: { memberId: 1, name: '관리자' },
  current: true,
  rules: [
    {
      path: 'common/G-01.md',
      ruleId: 'G-01',
      ruleVersion: 1,
      title: 'G-01 제목',
      severity: 'BLOCK',
      appTypes: ['frontend', 'fullstack'],
      autoChecked: false,
      source: source('G-01'),
    },
    {
      path: 'common/G-04.md',
      ruleId: 'G-04',
      ruleVersion: 1,
      title: 'G-04 제목',
      severity: 'BLOCK',
      appTypes: ['frontend', 'fullstack'],
      autoChecked: true,
      source: source('G-04'),
    },
  ],
}

const PREVIEW: RulePreview = {
  policySetVersion: 'policy-v1.2',
  checkRef: 'policy-v1.0',
  getRules: {
    frontend: { policySetId: 'gscode', policySetVersion: 'policy-v1.2', rules: [] },
    fullstack: { policySetId: 'gscode', policySetVersion: 'policy-v1.2', rules: [] },
  },
  rules: [],
  autoCheckedRuleIds: ['G-04'],
  changes: [{ ruleId: 'G-04', type: 'DELETED' }],
  warnings: ['G-04를 지워도 검사 버전 policy-v1.0 가 계속 자동 검사합니다.'],
}

async function mountView() {
  const wrapper = mount(RuleManagementView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

function rowOf(wrapper: Awaited<ReturnType<typeof mountView>>, ruleId: string) {
  const row = wrapper.findAll('tr').find((tr) => tr.findAll('td')[0]?.text() === ruleId)
  if (!row) throw new Error(`${ruleId} 줄이 없습니다`)
  return row
}

function buttonByText(text: string) {
  const button = Array.from(document.body.querySelectorAll('button')).find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) throw new Error(`${text} 버튼이 없습니다`)
  return button
}

describe('RuleManagementView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    localStorage.clear()
    document.body.innerHTML = ''
    vi.mocked(getRuleOverview).mockResolvedValue(OVERVIEW)
    vi.mocked(getRuleBundle).mockResolvedValue(BUNDLE)
  })

  it('현재 버전과 규칙의 자동 검사 여부를 보여 주고, 지난 버전에만 되돌리기 버튼을 둔다', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('지금 적용 중: policy-v1.1')
    expect(rowOf(wrapper, 'G-01').text()).toContain('AI 안내만')
    expect(rowOf(wrapper, 'G-04').text()).toContain('자동 검사')
    const rollbacks = wrapper.findAll('button').filter((b) => b.text().includes('되돌리기'))
    expect(rollbacks).toHaveLength(1)
  })

  it('바뀐 것이 없으면 미리보기와 발행을 막는다', async () => {
    const wrapper = await mountView()

    const publish = wrapper.findAll('button').find((b) => b.text() === '미리보기 후 발행')
    expect(publish?.attributes('disabled')).toBeDefined()
  })

  it('규칙을 지우면 삭제 예정으로 보여 주고 초안을 이 브라우저에 남기며 되살릴 수 있다', async () => {
    const wrapper = await mountView()

    await rowOf(wrapper, 'G-04').find('button[aria-label="G-04 삭제"]').trigger('click')

    expect(rowOf(wrapper, 'G-04').text()).toContain('삭제 예정')
    expect(JSON.parse(localStorage.getItem('gscode-ops:rule-draft') ?? 'null')?.files).toHaveLength(
      1,
    )
    await rowOf(wrapper, 'G-04').find('button').trigger('click')
    expect(rowOf(wrapper, 'G-04').text()).not.toContain('삭제 예정')
    expect(localStorage.getItem('gscode-ops:rule-draft')).toBeNull()
  })

  it('미리보기 뒤 확인하면 초안 전체를 발행하고 남긴 초안을 지운다', async () => {
    vi.mocked(previewRuleDraft).mockResolvedValue(PREVIEW)
    vi.mocked(publishRuleDraft).mockResolvedValue({
      policySetVersion: 'policy-v1.2',
      checkRef: 'policy-v1.0',
    })
    const wrapper = await mountView()
    await rowOf(wrapper, 'G-04').find('button[aria-label="G-04 삭제"]').trigger('click')

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '미리보기 후 발행')
      ?.trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('계속 자동 검사합니다')
    buttonByText('이대로 발행').click()
    await flushPromises()
    buttonByText('발행').click()
    await flushPromises()

    expect(publishRuleDraft).toHaveBeenCalledWith({
      baseVersion: 'policy-v1.1',
      files: [{ path: 'common/G-01.md', source: source('G-01') }],
    })
    expect(localStorage.getItem('gscode-ops:rule-draft')).toBeNull()
    expect(wrapper.text()).toContain('policy-v1.2을 발행했습니다')
  })

  it('형식 오류는 파일 경로와 이유를 보여 준다', async () => {
    vi.mocked(previewRuleDraft).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '잘못된 요청입니다.', null, [
        { field: 'common/G-01.md', reason: '빠진 절이 있습니다: ## 이유' },
      ]),
    )
    const wrapper = await mountView()
    await rowOf(wrapper, 'G-04').find('button[aria-label="G-04 삭제"]').trigger('click')

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '미리보기 후 발행')
      ?.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('common/G-01.md: 빠진 절이 있습니다: ## 이유')
  })

  it('남긴 초안의 바탕이 지금 버전이 아니면 발행을 막고 안내한다', async () => {
    localStorage.setItem(
      'gscode-ops:rule-draft',
      JSON.stringify({ baseVersion: 'policy-v1.0', files: [] }),
    )
    vi.mocked(getRuleBundle).mockResolvedValue({ ...BUNDLE, policySetVersion: 'policy-v1.0' })
    const wrapper = await mountView()

    expect(getRuleBundle).toHaveBeenCalledWith('policy-v1.0')
    expect(wrapper.text()).toContain('발행할 수 없습니다')
    const publish = wrapper.findAll('button').find((b) => b.text() === '미리보기 후 발행')
    expect(publish?.attributes('disabled')).toBeDefined()
  })

  it('되돌리기는 확인한 뒤 고른 버전을 현재 버전으로 바꾼다', async () => {
    vi.mocked(activateRuleVersion).mockResolvedValue({
      policySetVersion: 'policy-v1.0',
      checkRef: 'policy-v1.0',
    })
    const wrapper = await mountView()

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('이 버전으로 되돌리기'))
      ?.trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('현재 버전을 policy-v1.0(검사 버전')
    buttonByText('되돌리기').click()
    await flushPromises()

    expect(activateRuleVersion).toHaveBeenCalledWith('policy-v1.0')
    expect(wrapper.text()).toContain('현재 버전을 policy-v1.0으로 바꿨습니다')
  })
})
