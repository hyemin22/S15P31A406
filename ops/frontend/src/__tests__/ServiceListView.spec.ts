import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ServiceListView from '@/views/ServiceListView.vue'
import XDropdown from '@/components/x/XDropdown.vue'
import { ApiError } from '@/api/client'
import type * as lifecycleApi from '@/api/lifecycle'
import { getCleanupList, type CleanupItem } from '@/api/lifecycle'
import type * as serviceApi from '@/api/service'
import {
  getOverviewSummary,
  getServiceList,
  type OverviewSummary,
  type ServiceListItem,
} from '@/api/service'

vi.mock('@/api/service', () => ({
  getOverviewSummary: vi.fn<typeof serviceApi.getOverviewSummary>(),
  getServiceList: vi.fn<typeof serviceApi.getServiceList>(),
}))

vi.mock('@/api/lifecycle', () => ({
  getCleanupList: vi.fn<typeof lifecycleApi.getCleanupList>(),
}))

const SUMMARY: OverviewSummary = {
  total: 42,
  running: { count: 30, reviewing: 3 },
  unhealthy: { count: 2, unknown: 1 },
  inactive: 5,
  stopped: { count: 7, stopped: 4, archived: 3 },
  lifecycleHalted: { halted: false, gapDates: [] },
  checkedAt: '2026-10-19T14:02:00+09:00',
}

const OWNER = {
  memberId: 7,
  name: '박민수',
  employeeNo: null,
  department: null,
  retired: false,
}

const DATA_API: ServiceListItem = {
  projectId: 12,
  name: '데이터 API',
  type: 'FE_BE',
  status: 'OPERATING',
  reviewing: true,
  inactive: {
    detectedOn: '2026-10-12',
    notifiedOn: '2026-10-13',
    respondUntil: '2026-10-20',
    daysLeft: 1,
  },
  currentOperation: {
    operation: 'STOP',
    status: 'IN_PROGRESS',
    startedAt: '2026-10-19T14:02:11+09:00',
    actor: null,
  },
  appHealth: 'UNHEALTHY',
  environments: [
    { env: 'PROD', health: 'UNHEALTHY', cpuPercent: 91, memoryPercent: 77 },
    { env: 'DEV', health: 'HEALTHY', cpuPercent: null, memoryPercent: null },
  ],
  lastAccessedAt: '2026-09-11T17:42:10+09:00',
  owner: OWNER,
  usesAppDatabase: false,
}

const NOTICE_PAGE: ServiceListItem = {
  ...DATA_API,
  projectId: 13,
  name: '공지 페이지',
  type: 'STATIC_WEBSITE',
  reviewing: false,
  inactive: null,
  currentOperation: null,
  appHealth: 'NOT_APPLICABLE',
  environments: [{ env: 'PROD', health: 'NOT_APPLICABLE', cpuPercent: null, memoryPercent: null }],
  lastAccessedAt: null,
  owner: { ...OWNER, memberId: 8, name: '이영희', retired: true },
}

/** 정리 현황(LC-01)의 중단된 앱 한 건 */
const STOPPED_APP: CleanupItem = {
  projectId: 21,
  name: '재고 대시보드',
  type: 'FE_BE',
  environments: ['PROD'],
  owner: OWNER,
  enteredOn: '2026-10-01',
  notifiedOn: null,
  nextStageOn: '2026-10-31',
  daysLeft: 2,
  currentOperation: null,
  lastOperationFailed: true,
  autoStopHalted: false,
}

async function mountView(path = '/services') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/services', name: 'service-list', component: ServiceListView },
      { path: '/services/:projectId', name: 'service-detail', component: ServiceListView },
    ],
  })
  await router.push(path)
  await router.isReady()
  // 드롭다운 목록은 body로 옮겨 그려지므로 문서에 붙여 둡니다.
  const wrapper = mount(ServiceListView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return { wrapper, router }
}

function card(wrapper: Awaited<ReturnType<typeof mountView>>['wrapper'], label: string) {
  return wrapper.findAll('button[aria-pressed]').find((button) => button.text().startsWith(label))
}

/** 여러 개 고르기 드롭다운을 열고 글자가 같은 항목을 체크합니다. */
async function checkOption(
  wrapper: Awaited<ReturnType<typeof mountView>>['wrapper'],
  dropdown: string,
  texts: string[],
) {
  await wrapper.get(`button[aria-label="${dropdown}"]`).trigger('click')
  await flushPromises()
  for (const text of texts) {
    const option = Array.from(
      document.querySelectorAll<HTMLElement>('.x-multi-dropdown__menu .x-checkbox'),
    ).find((element) => element.textContent?.trim() === text)
    const input = option?.querySelector<HTMLInputElement>('input')
    if (!input) throw new Error(`항목을 찾지 못했습니다: ${text}`)
    input.click()
    await flushPromises()
  }
}

/** 조회 영역의 검색 버튼을 누릅니다. */
async function submit(wrapper: Awaited<ReturnType<typeof mountView>>['wrapper']) {
  await wrapper.get('form[role="search"]').trigger('submit')
  await flushPromises()
}

/** 조회 영역의 드롭다운에서 값을 고릅니다. */
async function choose(
  wrapper: Awaited<ReturnType<typeof mountView>>['wrapper'],
  label: string,
  value: string,
) {
  const dropdown = wrapper
    .findAllComponents(XDropdown)
    .find((item) => item.find(`[aria-label="${label}"]`).exists())
  if (!dropdown) throw new Error(`${label} 드롭다운이 없습니다.`)
  dropdown.vm.$emit('update:modelValue', value)
  await flushPromises()
}

enableAutoUnmount(afterEach)

describe('ServiceListView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getOverviewSummary).mockResolvedValue(SUMMARY)
    vi.mocked(getServiceList).mockResolvedValue({
      items: [DATA_API, NOTICE_PAGE],
      page: 1,
      totalCount: 2,
    })
    vi.mocked(getCleanupList).mockImplementation(async ({ stage }) => ({
      items: stage === 'STOPPED' ? [STOPPED_APP] : [],
      page: 1,
      totalCount: 1,
    }))
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('요약 카드는 전체·가동·장애·중단이고, 미접속 앱은 가동에 셉니다', async () => {
    const { wrapper } = await mountView()

    expect(
      wrapper
        .findAll('button[aria-pressed]')
        .slice(0, 4)
        .map((button) => button.text().slice(0, 2)),
    ).toEqual(['전체', '가동', '장애', '중단'])
    expect(card(wrapper, '전체')?.text()).toContain('42')
    expect(card(wrapper, '전체')?.attributes('aria-pressed')).toBe('true')
    // 가동 30 + 미접속 5
    expect(card(wrapper, '가동')?.text()).toContain('35')
    expect(card(wrapper, '가동')?.text()).toContain('심사 중 3')
    expect(card(wrapper, '장애')?.text()).toContain('확인 불가 1')
    expect(card(wrapper, '중단')?.text()).toContain('7')
    // 삭제된 앱은 할 수 있는 동작이 없어 카드를 두지 않고, 정리 현황도 부르지 않습니다.
    expect(getCleanupList).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('미접속')
  })

  it('수집 점검 실패로 자동 중단을 보류하면 화면에 원인을 보여준다', async () => {
    vi.mocked(getOverviewSummary).mockResolvedValue({
      ...SUMMARY,
      lifecycleHalted: { halted: true, gapDates: ['2026-10-01'] },
    })

    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('자동 중단을 보류')
    expect(wrapper.text()).toContain('2026-10-01')
  })

  it('목록 행에 상태 배지와 환경별 헬스·CPU·메모리, 담당자를 보여준다', async () => {
    const { wrapper } = await mountView()

    const row = wrapper.findAll('tbody tr')[0]
    expect(row?.text()).toContain('데이터 API')
    expect(row?.text()).toContain('풀스택 앱')
    expect(row?.text()).toContain('운영 중')
    expect(row?.text()).toContain('심사 중')
    expect(row?.text()).not.toContain('D-1')
    expect(row?.text()).toContain('중단 진행 중')
    expect(row?.text()).toContain('CPU 91% · 메모리 77%')
    expect(row?.text()).toContain('CPU — · 메모리 —')
    expect(row?.text()).toContain('09.11')
    expect(row?.text()).toContain('박민수')
  })

  it('서비스 유형은 DB 사용과 지난 값에 상관없이 정적 앱·풀스택 앱 둘로만 보여준다', async () => {
    vi.mocked(getServiceList).mockResolvedValue({
      items: [
        { ...DATA_API, usesAppDatabase: true },
        { ...DATA_API, projectId: 91, type: 'FE_BE_DB' },
        { ...DATA_API, projectId: 92, type: 'FE_ONLY' },
      ],
      page: 1,
      totalCount: 3,
    })
    const { wrapper } = await mountView()

    const types = wrapper.findAll('tbody tr').map((row) => row.findAll('td')[1]?.text())
    expect(types).toEqual(['풀스택 앱', '풀스택 앱', '정적 앱'])
  })

  it('정적 앱은 CPU·메모리 없이 해당 없음으로, 퇴사한 담당자는 배지로 보여준다', async () => {
    const { wrapper } = await mountView()

    const row = wrapper.findAll('tbody tr')[1]
    expect(row?.text()).toContain('해당 없음')
    expect(row?.text()).not.toContain('CPU')
    expect(row?.text()).toContain('접속 없음')
    expect(row?.text()).toContain('퇴사')
  })

  it('좁은 창에서 글자가 끊기지 않게 목록 표의 칸은 줄바꿈하지 않고, 조회 조건은 여러 줄로 나눌 수 있다', async () => {
    const { wrapper } = await mountView()

    const cells = wrapper.findAll('tbody td')
    expect(cells.length).toBeGreaterThan(0)
    expect(cells.every((cell) => cell.classes('x-table__cell--nowrap'))).toBe(true)
    expect(wrapper.find('form.x-filter-box').classes()).toContain('ops-filters')
  })

  it('카드를 누르면 쿼리를 바꾸고 그 조건으로 목록을 다시 불러온다', async () => {
    const { wrapper, router } = await mountView()

    await card(wrapper, '장애')?.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ health: 'UNHEALTHY' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({ health: 'UNHEALTHY', status: [], inactive: null, page: 1 }),
    )

    await card(wrapper, '가동')?.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ status: 'DEVELOPING,OPERATING' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({
        health: null,
        status: ['DEVELOPING', 'OPERATING'],
        inactive: null,
      }),
    )
  })

  it('중단 카드를 누르면 정리 현황으로 중단일·삭제 예정일 표를 보여준다', async () => {
    const { wrapper, router } = await mountView()

    await card(wrapper, '중단')?.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.query).toEqual({ stage: 'STOPPED' })
    expect(getCleanupList).toHaveBeenLastCalledWith({ stage: 'STOPPED', page: 1, size: 20 })
    expect(wrapper.text()).toContain('중단된 서비스')
    expect(wrapper.find('thead').text()).toContain('중단일')
    expect(wrapper.find('thead').text()).toContain('삭제 예정일')
    const row = wrapper.findAll('tbody tr')[0]
    expect(row?.text()).toContain('재고 대시보드')
    expect(row?.text()).toContain('10.01')
    expect(row?.text()).toContain('10.31')
    expect(row?.text()).toContain('2일 남음')
    expect(row?.text()).toContain('실패')
    // 정리 단계 표에는 서비스 목록의 검색·필터가 없습니다.
    expect(wrapper.find('form[role="search"]').exists()).toBe(false)
  })

  it('삭제 단계 쿼리로 들어와도 정리 현황을 부르지 않고 서비스 목록을 보여준다', async () => {
    await mountView('/services?stage=DISPOSED')

    expect(getCleanupList).not.toHaveBeenCalled()
    expect(getServiceList).toHaveBeenCalled()
  })

  it('쿼리로 들어오면 그 조건과 페이지로 목록을 불러오고 맞는 카드를 표시한다', async () => {
    const { wrapper } = await mountView(
      '/services?status=STOPPED,ARCHIVED&keyword=판매&sort=name&page=2',
    )

    expect(getServiceList).toHaveBeenCalledWith({
      status: ['STOPPED', 'ARCHIVED'],
      types: [],
      reviewing: false,
      inactive: null,
      health: null,
      keyword: '판매',
      sort: 'name',
      page: 2,
      size: 20,
    })
    // 상태 쿼리로 들어오면 카드 조건과 다르므로 어떤 카드도 고르지 않습니다.
    expect(wrapper.find('button[aria-pressed="true"]').exists()).toBe(false)
  })

  it('검색하면 검색어를 쿼리에 넣고 첫 페이지부터 다시 불러온다', async () => {
    const { wrapper, router } = await mountView('/services?page=3')

    await wrapper.find('input[aria-label="서비스·담당자 검색"]').setValue(' 데이터 ')
    await wrapper.find('form[role="search"]').trigger('submit')
    await flushPromises()

    expect(router.currentRoute.value.query).toEqual({ keyword: '데이터' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: '데이터', page: 1 }),
    )
  })

  // 로컬에서는 0.2초 남짓이지만 붐비는 CI 러너에서 기본 제한 5초를 넘긴 적이 있어 이 테스트만 15초로 둡니다.
  it('상태를 여러 개 고르고 검색하면 목록 순서대로 쿼리에 넣고, 개발 중·운영 중이면 가동 카드를 표시한다', async () => {
    const { wrapper, router } = await mountView()

    await checkOption(wrapper, '상태', ['운영 중', '개발 중'])
    // 고르기만 해서는 걸지 않습니다.
    expect(router.currentRoute.value.query).toEqual({})
    expect(getServiceList).toHaveBeenCalledTimes(1)
    await submit(wrapper)

    expect(router.currentRoute.value.query).toEqual({ status: 'DEVELOPING,OPERATING' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: ['DEVELOPING', 'OPERATING'], page: 1 }),
    )
    expect(card(wrapper, '가동')?.attributes('aria-pressed')).toBe('true')
  }, 15_000)

  it('앱 타입을 고르고 검색하면 지난 값까지 넓혀 다시 불러오고, 비활성은 상태 목록에 없다', async () => {
    const { wrapper, router } = await mountView()

    await checkOption(wrapper, '앱 타입', ['정적 앱', '풀스택 앱'])
    await submit(wrapper)

    expect(router.currentRoute.value.query).toEqual({ type: 'STATIC_WEBSITE,FE_BE' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({ types: ['STATIC_WEBSITE', 'FE_ONLY', 'FE_BE', 'FE_BE_DB'] }),
    )
    // 삭제(DISPOSED)된 앱은 상태 필터에서도 고를 수 없습니다.
    await checkOption(wrapper, '상태', [])
    const statusTexts = Array.from(
      document.querySelectorAll('.x-multi-dropdown__menu .x-checkbox'),
    ).map((element) => element.textContent?.trim())
    // 이전 보관 앱은 중단으로 보여 주므로 따로 고르지 않습니다.
    expect(statusTexts).not.toContain('보관')
    expect(statusTexts).not.toContain('비활성')
  })

  it('조건이 그대로여도 검색을 누르면 목록을 다시 불러온다', async () => {
    const { wrapper } = await mountView()
    expect(getServiceList).toHaveBeenCalledTimes(1)

    await submit(wrapper)

    expect(getServiceList).toHaveBeenCalledTimes(2)
  })

  it('초기화 버튼은 조건을 모두 풀고 바로 다시 불러오며, 정렬은 남긴다', async () => {
    const { wrapper, router } = await mountView(
      '/services?status=DEVELOPING&health=UNHEALTHY&reviewing=true&keyword=판매&sort=name',
    )

    await wrapper.get('form[role="search"] button[aria-label="초기화"]').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.query).toEqual({ sort: 'name' })
    expect(getServiceList).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: [], health: null, reviewing: false, keyword: '' }),
    )
    expect(
      wrapper.get<HTMLInputElement>('input[aria-label="서비스·담당자 검색"]').element.value,
    ).toBe('')
    expect(card(wrapper, '전체')?.attributes('aria-pressed')).toBe('true')
  })

  it('심사에서 심사 중만을 고르고 검색하면 심사 중인 앱만 불러오고, 전체로 돌리면 조건을 푼다', async () => {
    const { wrapper, router } = await mountView()

    await choose(wrapper, '심사', 'REVIEWING')
    expect(router.currentRoute.value.query).toEqual({})
    await submit(wrapper)
    expect(router.currentRoute.value.query).toEqual({ reviewing: 'true' })
    expect(getServiceList).toHaveBeenLastCalledWith(expect.objectContaining({ reviewing: true }))

    await choose(wrapper, '심사', 'ALL')
    await submit(wrapper)
    expect(router.currentRoute.value.query).toEqual({})
    expect(getServiceList).toHaveBeenLastCalledWith(expect.objectContaining({ reviewing: false }))
  })

  it('목록을 불러오지 못하면 안내를 보여준다', async () => {
    vi.mocked(getServiceList).mockRejectedValue(
      new ApiError(403, 'ERR-COMMON-03', '요청한 자원에 대한 접근 권한이 없습니다.'),
    )

    const { wrapper } = await mountView()

    expect(wrapper.find('[role="alert"]').text()).toBe('권한이 없습니다.')
    expect(wrapper.text()).not.toContain('조건에 맞는 서비스가 없습니다.')
  })

  it('30초마다 요약과 목록을 다시 불러온다', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    await mountView()
    expect(getOverviewSummary).toHaveBeenCalledTimes(1)
    expect(getServiceList).toHaveBeenCalledTimes(1)

    vi.advanceTimersByTime(30_000)
    await flushPromises()

    expect(getOverviewSummary).toHaveBeenCalledTimes(2)
    expect(getServiceList).toHaveBeenCalledTimes(2)
  })

  it('주기적 갱신이 한 번 실패해도 지난 목록을 그대로 두고 오류만 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const { wrapper } = await mountView()
    vi.mocked(getServiceList).mockRejectedValueOnce(
      new ApiError(502, 'ERR-COMMON-07', '외부 연동에 실패했습니다.', 'trace-1'),
    )

    vi.advanceTimersByTime(30_000)
    await flushPromises()

    expect(wrapper.find('[role="alert"]').text()).toBe(
      '잠시 후 다시 시도해 주세요. (문의 코드: trace-1)',
    )
    expect(wrapper.text()).toContain('데이터 API')
  })

  it('처음 받는 동안 요약 띠와 표에 스켈레톤을 두고, 받으면 내용으로 바꾼다', async () => {
    let resolveSummary!: (summary: OverviewSummary) => void
    let resolveList!: (page: Awaited<ReturnType<typeof getServiceList>>) => void
    vi.mocked(getOverviewSummary).mockImplementationOnce(
      () => new Promise((done) => (resolveSummary = done)),
    )
    vi.mocked(getServiceList).mockImplementationOnce(
      () => new Promise((done) => (resolveList = done)),
    )
    const { wrapper } = await mountView()

    const statuses = wrapper.findAll('[role="status"]').map((status) => status.text())
    expect(statuses).toEqual(['운영 현황을 불러오는 중', '서비스 목록을 불러오는 중'])
    expect(wrapper.get('table').element.closest('[aria-busy="true"]')).not.toBeNull()
    expect(wrapper.find('table .x-skeleton').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('서비스가 없습니다')

    resolveSummary(SUMMARY)
    resolveList({ items: [DATA_API], page: 1, totalCount: 1 })
    await flushPromises()
    expect(wrapper.find('[aria-busy="true"]').exists()).toBe(false)
    expect(wrapper.find('.x-skeleton').exists()).toBe(false)
    expect(card(wrapper, '전체')?.text()).toContain('42')
    expect(wrapper.text()).toContain('데이터 API')
  })
})
