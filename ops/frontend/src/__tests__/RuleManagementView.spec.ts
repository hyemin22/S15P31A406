import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import RuleManagementView from '@/views/RuleManagementView.vue'
import XDropdown from '@/components/x/XDropdown.vue'
import { ApiError } from '@/api/client'
import type * as ruleApi from '@/api/rule'
import {
  activateRuleVersion,
  deleteRuleVersion,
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
  deleteRuleVersion: vi.fn<typeof ruleApi.deleteRuleVersion>(),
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
  latestCheckRef: 'policy-v1.0',
  checkableRuleIds: ['G-04', 'G-05'],
  versions: [
    {
      policySetVersion: 'policy-v1.1',
      checkRef: 'policy-v1.0',
      autoCheckedRuleIds: ['G-04'],
      basedOn: 'policy-v1.0',
      publishedAt: '2026-10-27T10:00:00+09:00',
      publishedBy: { memberId: 1, name: '관리자' },
      ruleCount: 2,
      current: true,
    },
    {
      policySetVersion: 'policy-v1.0',
      checkRef: 'policy-v1.0',
      autoCheckedRuleIds: ['G-04'],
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

/** 지난 묶음: G-01 문장이 다르고(version 같음), G-04가 없고, G-10이 backend에 있습니다. */
const OLD_BUNDLE: RuleBundle = {
  policySetVersion: 'policy-v1.0',
  checkRef: 'policy-v1.0',
  basedOn: null,
  publishedAt: null,
  publishedBy: null,
  current: false,
  rules: [
    {
      ...BUNDLE.rules[0]!,
      source: source('G-01').replace('규칙 내용', '옛 규칙 내용'),
    },
    {
      path: 'backend/G-10.md',
      ruleId: 'G-10',
      ruleVersion: 1,
      title: 'G-10 제목',
      severity: 'BLOCK',
      appTypes: ['fullstack'],
      autoChecked: false,
      source: source('G-10'),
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
  autoCheckChanges: [],
  warnings: ['G-11는 자동 검사가 없어 AI 안내만 합니다.'],
}

async function mountView() {
  const wrapper = mount(RuleManagementView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** 초안은 묶음의 자동 검사 여부를 머리말 auto_check에 적어 둡니다. */
function autoChecked(text: string, value = true) {
  return text.replace('auto_fix_allowed: false', `auto_fix_allowed: false\nauto_check: ${value}`)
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

/** 파일 고르기 창에서 고른 것처럼 input에 파일을 넣고 change를 보냅니다. 폴더째 고르면 상대 경로가 붙습니다. */
async function choose(label: string, files: { path: string; source: string }[]) {
  const input = document.body.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)
  if (!input) throw new Error(`${label} 입력이 없습니다`)
  const list = files.map(({ path, source }) => {
    const file = new File([source], path.split('/').pop() ?? path, { type: 'text/markdown' })
    Object.defineProperty(file, 'webkitRelativePath', { value: path.includes('/') ? path : '' })
    return file
  })
  Object.defineProperty(input, 'files', { value: list, configurable: true })
  input.dispatchEvent(new Event('change'))
  await flushPromises()
}

async function openUpload(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await wrapper
    .findAll('button')
    .find((b) => b.text() === '규칙 파일 올리기')
    ?.trigger('click')
  await flushPromises()
}

function draftFiles() {
  return JSON.parse(localStorage.getItem('gscode-ops:rule-draft') ?? 'null')?.files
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
    const rollbacks = wrapper.findAll('button').filter((b) => b.text().includes('롤백'))
    expect(rollbacks).toHaveLength(1)
  })

  it('검사 구현이 있는 규칙만 자동 검사를 켜고 끄며, 자동 검사만 바꿔도 발행할 수 있다', async () => {
    vi.mocked(previewRuleDraft).mockResolvedValue({
      ...PREVIEW,
      changes: [],
      autoCheckedRuleIds: [],
      autoCheckChanges: [{ ruleId: 'G-04', autoChecked: false }],
      warnings: [],
    })
    const wrapper = await mountView()
    const publish = () => wrapper.findAll('button').find((b) => b.text() === '미리보기 후 발행')

    // 검사 구현이 없는 G-01은 고를 수 없고 이유를 보여 줍니다.
    expect(rowOf(wrapper, 'G-01').text()).toContain('검사 구현 없음, AI 안내만')
    expect(rowOf(wrapper, 'G-01').find('[role="switch"]').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('G-04, G-05')
    expect(publish()?.attributes('disabled')).toBeDefined()

    await rowOf(wrapper, 'G-04').find('[role="switch"]').trigger('click')

    expect(rowOf(wrapper, 'G-04').text()).toContain('자동 검사 바뀜')
    expect(rowOf(wrapper, 'G-04').text()).toContain('AI 안내만')
    expect(draftFiles()).toContainEqual({
      path: 'common/G-04.md',
      source: autoChecked(source('G-04'), false),
    })
    expect(publish()?.attributes('disabled')).toBeUndefined()
    await publish()?.trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('G-04 자동 검사 끔')
  })

  it('검사 구현이 없는 규칙의 auto_check: true는 경고하고 AI 안내만 한다', async () => {
    const wrapper = await mountView()
    await openUpload(wrapper)
    await choose('규칙 파일 올리기', [{ path: 'G-01.md', source: autoChecked(source('G-01', 2)) }])

    expect(rowOf(wrapper, 'G-01').text()).toContain('검사 구현 없음, AI 안내만')
    expect(wrapper.text()).toContain('G-01는 머리말이 auto_check: true지만')
  })

  it('발행된 묶음이 없으면 안내를 보여 주고 바탕 없이 첫 묶음을 발행한다', async () => {
    vi.mocked(getRuleOverview).mockResolvedValue({
      currentVersion: null,
      latestCheckRef: 'policy-v1.0',
      checkableRuleIds: ['G-04', 'G-05'],
      versions: [],
    })
    vi.mocked(previewRuleDraft).mockResolvedValue({
      ...PREVIEW,
      policySetVersion: 'policy-v1.0',
      changes: [{ ruleId: 'G-01', type: 'ADDED' }],
      warnings: [],
    })
    vi.mocked(publishRuleDraft).mockResolvedValue({
      policySetVersion: 'policy-v1.0',
      checkRef: 'policy-v1.0',
    })
    const wrapper = await mountView()

    expect(getRuleBundle).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('지금 적용 중: 없음')
    expect(wrapper.text()).toContain('아직 발행된 규칙 묶음이 없습니다')
    expect(wrapper.text()).toContain('첫 규칙 묶음 발행')
    expect(wrapper.text()).not.toContain('발행할 수 없습니다')

    await openUpload(wrapper)
    await choose('규칙 파일 올리기', [{ path: 'G-01.md', source: source('G-01') }])
    expect(rowOf(wrapper, 'G-01').text()).toContain('새 규칙')
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '미리보기 후 발행')
      ?.trigger('click')
    await flushPromises()
    buttonByText('이대로 발행').click()
    await flushPromises()
    buttonByText('발행').click()
    await flushPromises()

    expect(publishRuleDraft).toHaveBeenCalledWith({
      baseVersion: null,
      files: [{ path: 'common/G-01.md', source: source('G-01') }],
    })
    expect(wrapper.text()).toContain('policy-v1.0을 발행했습니다')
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
    await rowOf(wrapper, 'G-04')
      .findAll('button')
      .find((b) => b.text() === '되살리기')
      ?.trigger('click')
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
    expect(document.body.textContent).toContain('자동 검사가 없어 AI 안내만')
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

  it('롤백은 확인한 뒤 고른 버전을 현재 버전으로 바꾼다', async () => {
    vi.mocked(activateRuleVersion).mockResolvedValue({
      policySetVersion: 'policy-v1.0',
      checkRef: 'policy-v1.0',
    })
    const wrapper = await mountView()

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('이 버전으로 롤백'))
      ?.trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('현재 버전을 policy-v1.0(검사 버전')
    buttonByText('롤백').click()
    await flushPromises()

    expect(activateRuleVersion).toHaveBeenCalledWith('policy-v1.0')
    expect(wrapper.text()).toContain('현재 버전을 policy-v1.0으로 바꿨습니다')
  })

  it('폴더를 자동으로 두면 같은 ID 규칙의 폴더나 common에 넣는다', async () => {
    const wrapper = await mountView()
    await openUpload(wrapper)

    await choose('규칙 파일 올리기', [
      { path: 'G-01.md', source: source('G-01', 2) },
      { path: 'G-11.md', source: source('G-11') },
    ])

    expect(draftFiles()).toEqual([
      { path: 'common/G-01.md', source: source('G-01', 2) },
      { path: 'common/G-04.md', source: autoChecked(source('G-04')) },
      { path: 'common/G-11.md', source: source('G-11') },
    ])
    expect(wrapper.text()).toContain('규칙 파일 2개를 초안에 넣었습니다.')
    expect(rowOf(wrapper, 'G-11').text()).toContain('새 규칙')
  })

  it('폴더를 고르면 올린 파일을 모두 그 폴더에 넣고 옮긴 규칙을 목록과 미리보기에 보여 준다', async () => {
    vi.mocked(previewRuleDraft).mockResolvedValue({ ...PREVIEW, changes: [], warnings: [] })
    const wrapper = await mountView()
    await openUpload(wrapper)
    wrapper.findComponent(XDropdown).vm.$emit('update:modelValue', 'frontend')
    await flushPromises()

    await choose('규칙 파일 올리기', [
      { path: 'G-01.md', source: source('G-01') },
      { path: 'G-12.md', source: source('G-12') },
      { path: 'notes.md', source: '메모' },
    ])

    expect(draftFiles().map((file: { path: string }) => file.path)).toEqual([
      'common/G-04.md',
      'frontend/G-01.md',
      'frontend/G-12.md',
    ])
    expect(wrapper.text()).toContain('common/G-01.md → frontend/G-01.md')
    expect(wrapper.text()).toContain('notes.md: 규칙 ID(G-xx)를 찾을 수 없습니다.')
    expect(rowOf(wrapper, 'G-01').text()).toContain('common/G-01.md에서 폴더 옮김')

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '미리보기 후 발행')
      ?.trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('폴더 옮김 common/G-01.md → frontend/G-01.md')
  })

  it('폴더째 올리면 세 폴더 아래 G-xx.md만 각 폴더에 넣고 건너뛴 파일을 알려 준다', async () => {
    const wrapper = await mountView()
    await openUpload(wrapper)

    await choose('규칙 폴더 올리기', [
      { path: 'policies/README.md', source: '# 규칙' },
      { path: 'policies/common/G-01.md', source: source('G-01') },
      { path: 'policies/backend/G-06.md', source: source('G-06') },
      { path: 'policies/frontend/G-09.md', source: source('G-08') },
      { path: 'policies/frontend/G-06.md', source: source('G-06') },
      { path: 'policies/docs/G-20.md', source: source('G-20') },
    ])

    expect(draftFiles().map((file: { path: string }) => file.path)).toEqual([
      'backend/G-06.md',
      'common/G-01.md',
      'common/G-04.md',
    ])
    expect(wrapper.text()).toContain('규칙 파일 2개를 초안에 넣었습니다.')
    expect(wrapper.text()).toContain('넣지 않은 파일 4개가 있습니다.')
    expect(wrapper.text()).toContain(
      'policies/README.md: common·frontend·backend 폴더 아래 G-xx.md가 아닙니다.',
    )
    expect(wrapper.text()).toContain(
      'policies/frontend/G-09.md: 규칙 형식이 아니거나 id가 파일 이름과 다릅니다.',
    )
    expect(wrapper.text()).toContain('policies/frontend/G-06.md: G-06가 다른 폴더에도 있습니다.')
    expect(wrapper.text()).toContain('policies/docs/G-20.md: common·frontend·backend')
  })

  describe('버전 상세', () => {
    beforeEach(() => {
      vi.mocked(getRuleBundle).mockImplementation(async (version) =>
        version === 'policy-v1.0' ? OLD_BUNDLE : BUNDLE,
      )
    })

    async function clickDetail(wrapper: Awaited<ReturnType<typeof mountView>>) {
      const row = wrapper
        .findAll('tr')
        .find((tr) => tr.findAll('td')[0]?.text().startsWith('policy-v1.0'))
      await row
        ?.findAll('button')
        .find((b) => b.text() === '상세')
        ?.trigger('click')
      await flushPromises()
    }

    async function openDetail() {
      const wrapper = await mountView()
      await clickDetail(wrapper)
      return wrapper
    }

    it('규칙 원문과 검사 버전, 현재 버전과 다른 점을 보여 준다', async () => {
      await openDetail()

      const text = document.body.textContent ?? ''
      expect(text).toContain('검사 버전 policy-v1.0 · 바탕 Git 원본')
      expect(text).toContain('현재 버전(policy-v1.1)과 다른 점')
      expect(text).toContain('G-01 내용 다름(version 1, 현재 1)')
      expect(text).toContain('G-04 이 버전에 없음')
      expect(text).toContain('G-10 현재 버전에 없음')
      expect(text).toContain('옛 규칙 내용')
    })

    it('상세에서 롤백하면 영향을 알린 뒤 포인터를 바꾼다', async () => {
      vi.mocked(activateRuleVersion).mockResolvedValue({
        policySetVersion: 'policy-v1.0',
        checkRef: 'policy-v1.0',
      })
      await openDetail()

      buttonByText('이 버전으로 롤백').click()
      await flushPromises()
      expect(document.body.textContent).toContain('AI는 다음 get_rules·get_rule 조회부터')
      expect(document.body.textContent).toContain(
        '다음 배포 요청부터 Jenkins는 검사 버전 policy-v1.0로 판정합니다',
      )
      buttonByText('롤백').click()
      await flushPromises()

      expect(activateRuleVersion).toHaveBeenCalledWith('policy-v1.0')
    })

    it('버전 삭제는 영향을 알린 뒤 지우고, 서버가 거절하면 이유를 보여 준다', async () => {
      vi.mocked(deleteRuleVersion).mockResolvedValue()
      const wrapper = await openDetail()

      buttonByText('버전 삭제').click()
      await flushPromises()
      expect(document.body.textContent).toContain('get_rule을 부르면 찾을 수 없습니다')
      buttonByText('삭제').click()
      await flushPromises()

      expect(deleteRuleVersion).toHaveBeenCalledWith('policy-v1.0')
      expect(wrapper.text()).toContain('policy-v1.0을 지웠습니다.')

      vi.mocked(deleteRuleVersion).mockRejectedValue(
        new ApiError(409, 'ERR-RULE-05', '현재 적용 중인 규칙 묶음은 지울 수 없습니다.'),
      )
      await clickDetail(wrapper)
      buttonByText('버전 삭제').click()
      await flushPromises()
      buttonByText('삭제').click()
      await flushPromises()
      expect(wrapper.text()).toContain('현재 적용 중인 규칙 묶음은 지울 수 없습니다.')
    })

    it('이 버전으로 초안을 만들면 바탕은 현재 버전으로 두고 내용이 다른 규칙은 version을 올린다', async () => {
      const wrapper = await openDetail()

      buttonByText('이 버전으로 초안 만들기').click()
      await flushPromises()

      const stored = JSON.parse(localStorage.getItem('gscode-ops:rule-draft') ?? 'null')
      expect(stored.baseVersion).toBe('policy-v1.1')
      expect(stored.files.map((file: { path: string }) => file.path)).toEqual([
        'common/G-01.md',
        'backend/G-10.md',
      ])
      expect(stored.files[0].source).toContain('version: 2')
      expect(stored.files[0].source).toContain('옛 규칙 내용')
      expect(wrapper.text()).toContain('바탕은 지금 버전 policy-v1.1입니다')
      expect(wrapper.text()).toContain('G-01 → version 2')
      expect(rowOf(wrapper, 'G-04').text()).toContain('삭제 예정')
      expect(rowOf(wrapper, 'G-10').text()).toContain('새 규칙')
    })

    it('고친 초안이 있으면 덮어쓸지 묻는다', async () => {
      const wrapper = await mountView()
      await rowOf(wrapper, 'G-04').find('button[aria-label="G-04 삭제"]').trigger('click')
      await clickDetail(wrapper)

      buttonByText('이 버전으로 초안 만들기').click()
      await flushPromises()
      expect(document.body.textContent).toContain('고친 내용은 사라집니다')
      buttonByText('덮어쓰기').click()
      await flushPromises()

      expect(wrapper.text()).toContain('policy-v1.0의 규칙으로 초안을 만들었습니다')
    })
  })
})
