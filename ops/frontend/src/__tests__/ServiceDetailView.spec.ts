import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ServiceDetailView from '@/views/ServiceDetailView.vue'
import { ApiError } from '@/api/client'
import type * as lifecycleApi from '@/api/lifecycle'
import {
  deleteService,
  extendService,
  getLifecycleEvents,
  getRestartCheck,
  restartService,
  restoreService,
  revertDevRelease,
  stopService,
  type LifecycleEvent,
  type OperationStarted,
} from '@/api/lifecycle'
import type * as appDatabaseApi from '@/api/appDatabase'
import type * as memberApi from '@/api/member'
import { searchMembers } from '@/api/member'
import type * as serviceApi from '@/api/service'
import {
  changeOwner,
  getServiceDetail,
  getServiceErrors,
  getServiceHealth,
  getServiceMetrics,
  getServiceUsage,
  type ServiceDetail,
  type ServiceErrors,
  type ServiceHealth,
  type ServiceMetrics,
  type ServiceUsage,
} from '@/api/service'

vi.mock('@/api/service', () => ({
  changeOwner: vi.fn<typeof serviceApi.changeOwner>(),
  getServiceDetail: vi.fn<typeof serviceApi.getServiceDetail>(),
  getServiceErrors: vi.fn<typeof serviceApi.getServiceErrors>(),
  getServiceHealth: vi.fn<typeof serviceApi.getServiceHealth>(),
  getServiceMetrics: vi.fn<typeof serviceApi.getServiceMetrics>(),
  getServiceUsage: vi.fn<typeof serviceApi.getServiceUsage>(),
}))

// 앱 DB 카드(S15P31A406-349)는 AppDatabaseCard.spec.ts에서 봅니다. 여기서는 앱 DB를 쓸 수 없는 앱으로 두어 카드를 숨깁니다.
vi.mock('@/api/appDatabase', () => ({
  WRITE_CONFIRM_REQUIRED: 'ERR-ADB-03',
  getAppDatabase: vi.fn<typeof appDatabaseApi.getAppDatabase>(async (projectId) => ({
    projectId,
    available: false,
    sizeLimitBytes: 0,
    promoting: false,
    databases: [],
  })),
  getAppDatabaseTables: vi.fn<typeof appDatabaseApi.getAppDatabaseTables>(),
  getAppSqlLogs: vi.fn<typeof appDatabaseApi.getAppSqlLogs>(),
  runAdminSql: vi.fn<typeof appDatabaseApi.runAdminSql>(),
  vacuumAppTable: vi.fn<typeof appDatabaseApi.vacuumAppTable>(),
}))

vi.mock('@/api/member', () => ({
  searchMembers: vi.fn<typeof memberApi.searchMembers>(),
}))

vi.mock('@/api/lifecycle', () => ({
  deleteService: vi.fn<typeof lifecycleApi.deleteService>(),
  getLifecycleEvents: vi.fn<typeof lifecycleApi.getLifecycleEvents>(),
  stopService: vi.fn<typeof lifecycleApi.stopService>(),
  restartService: vi.fn<typeof lifecycleApi.restartService>(),
  restoreService: vi.fn<typeof lifecycleApi.restoreService>(),
  extendService: vi.fn<typeof lifecycleApi.extendService>(),
  getRestartCheck: vi.fn<typeof lifecycleApi.getRestartCheck>(),
  revertDevRelease: vi.fn<typeof lifecycleApi.revertDevRelease>(),
}))

const DETAIL: ServiceDetail = {
  projectId: 12,
  name: '데이터 API',
  type: 'FE_BE',
  status: 'OPERATING',
  reviewing: false,
  owner: { memberId: 7, name: '박민수', employeeNo: null, department: null, retired: false },
  domain: 'data-api',
  repoUrl: 'gscode/data-api',
  template: { templateId: 2, name: 'fullstack' },
  lastAccessedAt: '2026-10-18T17:42:10+09:00',
  expiresAt: null,
  createdAt: '2026-08-01T10:00:00+09:00',
  environments: [
    {
      env: 'PROD',
      artifact: 'data-api:v3.2.1',
      health: 'UNHEALTHY',
      lastHealthyAt: '2026-10-19T13:59:30+09:00',
      url: 'https://data-api.gscode.co.kr',
      lastDeployedAt: null,
    },
    {
      env: 'DEV',
      artifact: 'data-api:v3.3.0',
      health: 'HEALTHY',
      lastHealthyAt: '2026-10-19T14:02:00+09:00',
      url: 'https://data-api.dev.gscode.co.kr',
      lastDeployedAt: null,
    },
  ],
  lifecycle: {
    stage: 'ACTIVE',
    enteredOn: null,
    nextStageOn: null,
    daysLeft: null,
    notifiedOn: null,
    respondUntil: null,
    backupTarget: 'SHARED_DB_TABLES',
    latestBackup: null,
    autoStopHalted: false,
  },
  currentOperation: null,
  lastOperation: null,
  allowedActions: ['STOP'],
}

const HEALTH: ServiceHealth = {
  projectId: 12,
  type: 'FE_BE',
  appHealth: 'UNHEALTHY',
  environments: [
    {
      env: 'PROD',
      health: 'UNHEALTHY',
      consecutiveFailures: 4,
      lastCheckedAt: '2026-10-19T14:02:00+09:00',
      lastHealthyAt: '2026-10-19T13:59:30+09:00',
      changedAt: '2026-10-19T14:00:30+09:00',
      startingUntil: null,
    },
  ],
}

const METRICS: ServiceMetrics = {
  env: 'PROD',
  range: '24h',
  limits: null,
  points: [
    {
      at: '2026-10-19T13:50:00+09:00',
      requestsPerSecond: 10,
      avgResponseMs: 80,
      cpuMillicores: 500,
      memoryMiB: 650,
    },
    {
      at: '2026-10-19T13:55:00+09:00',
      requestsPerSecond: 12.4,
      avgResponseMs: 85.3,
      cpuMillicores: 610,
      memoryMiB: 700,
    },
    {
      at: '2026-10-19T14:00:00+09:00',
      requestsPerSecond: null,
      avgResponseMs: null,
      cpuMillicores: null,
      memoryMiB: null,
    },
  ],
  pods: [
    { pod: 'sales-abc', points: [] },
    { pod: 'sales-xyz', points: [] },
  ],
}

const ERRORS: ServiceErrors = {
  env: 'PROD',
  range: '24h',
  total5xx: 1356,
  total5xxByStatus: { '500': 1300, '503': 56 },
  points: [
    { at: '2026-10-19T13:50:00+09:00', count: 12, byStatus: { '500': 12 } },
    { at: '2026-10-19T13:55:00+09:00', count: 42, byStatus: { '500': 40, '503': 2 } },
  ],
  totalErrorLogs: 7,
  errorLogPoints: [
    { at: '2026-10-19T13:50:00+09:00', count: 3 },
    { at: '2026-10-19T13:55:00+09:00', count: 4 },
  ],
  recentErrors: [
    {
      at: '2026-10-19T13:59:52+09:00',
      source: 'BE',
      message: 'GET /api/v1/sales upstream timeout',
    },
    { at: '2026-10-19T13:58:10+09:00', source: 'FE', message: 'TypeError: data is undefined' },
  ],
  warnings: [],
}

const USAGE: ServiceUsage = {
  range: '30d',
  env: null,
  lastAccessedAt: '2026-10-18T18:03:27+09:00',
  totalUsers: 133,
  days: [
    { date: '2026-10-16', userCount: 12 },
    { date: '2026-10-17', userCount: 0 },
    { date: '2026-10-18', userCount: 61 },
  ],
}

const STARTED: LifecycleEvent = {
  eventId: 1,
  type: 'STOP_STARTED',
  actor: { memberId: 1, name: '박관리' },
  detail: '사용 부서 요청',
  failedStep: null,
  backupKey: null,
  respondUntil: null,
  createdAt: '2026-10-19T14:02:11+09:00',
}

async function mountView(path = '/services/12') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/services/:projectId', name: 'service-detail', component: ServiceDetailView },
      { path: '/services', name: 'service-list', component: ServiceDetailView },
    ],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(ServiceDetailView, {
    props: { projectId: 12 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 문서 전체에서 찾습니다. 제목 옆 아이콘 버튼은 aria-label로 찾습니다. */
function buttonByText(text: string): HTMLButtonElement | undefined {
  return Array.from(document.querySelectorAll('button')).find(
    (button) =>
      button.textContent?.trim() === text ||
      (!button.textContent?.trim() && button.getAttribute('aria-label') === text),
  )
}

/** x-tab-box 탭은 누를 때(click) 바뀝니다. */
async function openTab(wrapper: Awaited<ReturnType<typeof mountView>>, name: string) {
  const trigger = wrapper.findAll('[role="tab"]').find((tab) => tab.text() === name)
  if (!trigger) throw new Error(`${name} 탭이 없습니다`)
  await trigger.trigger('click')
  await flushPromises()
}

async function openDialog(button: string) {
  buttonByText(button)?.click()
  await flushPromises()
}

async function openStopDialog() {
  await openDialog('서비스 중단')
}

async function typeReason(reason: string) {
  const textarea = document.querySelector<HTMLTextAreaElement>('#action-reason')
  if (!textarea) throw new Error('사유 입력칸이 없습니다')
  textarea.value = reason
  textarea.dispatchEvent(new Event('input'))
  await flushPromises()
}

enableAutoUnmount(afterEach)

beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(getServiceDetail).mockResolvedValue(DETAIL)
  vi.mocked(getServiceHealth).mockResolvedValue(HEALTH)
  vi.mocked(getServiceMetrics).mockResolvedValue(METRICS)
  vi.mocked(getServiceErrors).mockResolvedValue(ERRORS)
  vi.mocked(getServiceUsage).mockResolvedValue(USAGE)
  vi.mocked(getLifecycleEvents).mockResolvedValue({ items: [], page: 1, totalCount: 0 })
  vi.mocked(getRestartCheck).mockResolvedValue({ ready: true, blockers: [] })
})

// 운영 상세와 앱 상세(배포 포털 앱 상세 iframe)를 탭으로 바꿉니다(S15P31A406-497).
describe('ServiceDetailView 운영 상세 · 앱 상세 탭', () => {
  const PORTAL = 'https://portal.example.invalid'
  beforeEach(() => vi.stubEnv('VITE_PORTAL_URL', PORTAL))
  afterEach(() => vi.unstubAllEnvs())

  it('처음엔 운영 상세를 보여 주고, 앱 상세 탭을 누르면 페이지 이동 없이 view=app으로 포털 앱 상세를 연다', async () => {
    const wrapper = await mountView()
    const tabs = wrapper.findAll('[role="tablist"][aria-label="상세 보기"] [role="tab"]')
    expect(tabs.map((tab) => tab.text())).toEqual(['운영 상세', '앱 상세'])
    expect(tabs[0]!.attributes('aria-selected')).toBe('true')
    expect(wrapper.text()).toContain('처리 이력')
    expect(wrapper.find('iframe').exists()).toBe(false)

    await tabs[1]!.trigger('click')
    await flushPromises()

    expect(wrapper.vm.$route.fullPath).toBe('/services/12?view=app')
    expect(wrapper.get('iframe').attributes('src')).toBe(`${PORTAL}/embed/apps/12`)
    expect(wrapper.get('iframe').attributes('title')).toBe('데이터 API 앱 상세')
    expect(wrapper.text()).not.toContain('처리 이력')

    await wrapper
      .findAll('[role="tablist"][aria-label="상세 보기"] [role="tab"]')[0]!
      .trigger('click')
    await flushPromises()
    expect(wrapper.vm.$route.fullPath).toBe('/services/12')
    expect(wrapper.find('iframe').exists()).toBe(false)
  })

  it('view=app으로 들어오면 앱 상세를 열고, 포털이 앱을 지웠다고 알리면 운영 현황으로 돌아간다', async () => {
    const wrapper = await mountView('/services/12?view=app')
    expect(wrapper.get('iframe').attributes('src')).toBe(`${PORTAL}/embed/apps/12`)

    // 다른 출처나 다른 앱의 알림은 무시합니다.
    const deleted = { type: 'gscode:app-deleted', projectId: 12 }
    window.dispatchEvent(
      new MessageEvent('message', { origin: 'https://evil.example.invalid', data: deleted }),
    )
    window.dispatchEvent(
      new MessageEvent('message', { origin: PORTAL, data: { ...deleted, projectId: 99 } }),
    )
    await flushPromises()
    expect(wrapper.vm.$route.name).toBe('service-detail')

    window.dispatchEvent(new MessageEvent('message', { origin: PORTAL, data: deleted }))
    await flushPromises()
    expect(wrapper.vm.$route.name).toBe('service-list')
  })

  it('포털 주소가 없으면 앱 상세 대신 안내를 보여 준다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    const wrapper = await mountView('/services/12?view=app')
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.text()).toContain('배포 포털 주소(VITE_PORTAL_URL)가 없어')
  })
})

describe('ServiceDetailView 상세 정보', () => {
  it('앱 타입·상태 배지와 담당자·저장소·템플릿·생성일을 보여준다', async () => {
    const wrapper = await mountView()

    expect(wrapper.find('h2').text()).toBe('데이터 API')
    expect(wrapper.text()).toContain('풀스택 앱')
    expect(wrapper.text()).toContain('운영 중')
    expect(wrapper.text()).toContain('박민수')
    expect(wrapper.text()).toContain('gscode/data-api')
    expect(wrapper.text()).toContain('fullstack')
    expect(wrapper.text()).toContain('2026.08.01')
  })

  it('환경마다 산출물·헬스·연속 실패·주소를 보여준다', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('data-api:v3.2.1')
    expect(wrapper.text()).toContain('장애 · 연속 실패 4회')
    expect(wrapper.text()).toContain('data-api:v3.3.0')
    expect(wrapper.find('a[href="https://data-api.gscode.co.kr"]').exists()).toBe(true)
  })

  it('헬스 조회가 실패해도 상세는 보여주고 안내를 덧붙인다', async () => {
    vi.mocked(getServiceHealth).mockRejectedValue(new ApiError(500, 'ERR-COMMON-05', '오류'))
    const wrapper = await mountView()

    expect(wrapper.find('h2').text()).toBe('데이터 API')
    expect(wrapper.text()).toContain('헬스 정보를 불러오지 못했습니다.')
  })

  it('없는 서비스면 찾을 수 없다고 안내한다', async () => {
    vi.mocked(getServiceDetail).mockRejectedValue(new ApiError(404, 'ERR-PROJ-01', '없음'))
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('서비스를 찾을 수 없습니다.')
  })

  it('가동 중이면 정리 상태를 보여주지 않는다', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).not.toContain('정리 상태')
  })

  it('미접속 단계는 화면에 보이지 않아 정리 박스를 그리지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      lifecycle: {
        ...DETAIL.lifecycle,
        stage: 'INACTIVE',
        enteredOn: '2026-10-12',
        notifiedOn: '2026-10-13',
        nextStageOn: '2026-10-20',
        respondUntil: '2026-10-20',
        daysLeft: 1,
      },
    })
    const wrapper = await mountView()

    expect(wrapper.text()).not.toContain('정리 상태')
    expect(wrapper.text()).not.toContain('예고 시작일')
    expect(wrapper.text()).not.toContain('미접속')
  })

  it('중단된 앱은 삭제 예정일을 보여주고, 백업은 비활성 전이라 보여주지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      status: 'STOPPED',
      allowedActions: ['RESTART'],
      lifecycle: {
        ...DETAIL.lifecycle,
        stage: 'STOPPED',
        enteredOn: '2026-10-19',
        nextStageOn: '2026-11-18',
        daysLeft: 30,
        backupTarget: 'NONE',
      },
    })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('삭제 예정일')
    expect(wrapper.text()).toContain('11.18 (D-30)')
    expect(wrapper.text()).toContain('백업 없음')
  })

  it('백업 대상이 없는 앱이 비활성이 되면 이전 백업 만료일과 백업 없음을 보여준다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      status: 'DISPOSED',
      allowedActions: [],
      lifecycle: {
        ...DETAIL.lifecycle,
        stage: 'DISPOSED',
        enteredOn: '2026-11-18',
        nextStageOn: '2027-02-16',
        daysLeft: 90,
        backupTarget: 'NONE',
      },
    })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('이전 백업 만료일')
    expect(wrapper.text()).toContain('보관한 데이터 백업')
    expect(wrapper.text()).toContain('백업 없음')
  })

  it('마지막 작업이 실패했으면 원인을 안내한다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      lastOperation: {
        operation: 'STOP',
        status: 'FAILED',
        failedStep: 'BACKUP',
        detail: '백업 저장소 응답 없음',
        finishedAt: '2026-10-19T00:31:12+09:00',
      },
    })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('중단에 실패했습니다. 원인: 백업 저장소 응답 없음')
  })
})

describe('ServiceDetailView 리소스 탭', () => {
  it('첫 환경의 24시간 지표를 불러와 지표마다 최근 값을 보여준다', async () => {
    const wrapper = await mountView()

    expect(getServiceMetrics).toHaveBeenCalledWith(12, 'PROD', '24h')
    expect(wrapper.text()).toContain('12.4')
    expect(wrapper.text()).toContain('85 ms')
    expect(wrapper.text()).toContain('610m')
    expect(wrapper.text()).toContain('700 MiB')
    expect(wrapper.findAll('svg[role="img"]')).toHaveLength(4)
  })

  it('지표마다 앱 합계의 기간 평균과 최대를 보여준다', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('평균 11.2 · 최대 12.4')
    expect(wrapper.text()).toContain('평균 83 ms · 최대 85 ms')
    expect(wrapper.text()).toContain('평균 555m · 최대 610m')
    expect(wrapper.text()).toContain('평균 675 MiB · 최대 700 MiB')
  })

  it('상한이 있어도 최대는 상한이 아니라 실제 값의 최대다', async () => {
    vi.mocked(getServiceMetrics).mockResolvedValue({
      ...METRICS,
      limits: { cpuMillicores: 1000, memoryMiB: 1024 },
    })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('최대 610m')
    expect(wrapper.text()).not.toContain('최대 1,000m')
  })

  it('리소스 탭을 열어 두면 30초마다 다시 불러오고 다른 탭을 보면 멈춘다', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    try {
      const wrapper = await mountView()
      expect(getServiceMetrics).toHaveBeenCalledTimes(1)
      expect(wrapper.text()).toContain('30초마다 갱신')

      await vi.advanceTimersByTimeAsync(30_000)
      expect(getServiceMetrics).toHaveBeenCalledTimes(2)
      expect(getServiceMetrics).toHaveBeenLastCalledWith(12, 'PROD', '24h')

      await openTab(wrapper, '오류')
      await vi.advanceTimersByTimeAsync(60_000)
      expect(getServiceMetrics).toHaveBeenCalledTimes(2)

      // 리소스 탭으로 돌아오면 바로 최신 값으로 맞추고 다시 30초마다 부릅니다.
      await openTab(wrapper, '리소스')
      expect(getServiceMetrics).toHaveBeenCalledTimes(3)
      await vi.advanceTimersByTimeAsync(30_000)
      expect(getServiceMetrics).toHaveBeenCalledTimes(4)
    } finally {
      vi.useRealTimers()
    }
  })

  it('브라우저 탭이 숨겨지면 멈추고 다시 보이면 바로 불러온다', async () => {
    let state: DocumentVisibilityState = 'visible'
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state })
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    try {
      await mountView()
      expect(getServiceMetrics).toHaveBeenCalledTimes(1)

      state = 'hidden'
      document.dispatchEvent(new Event('visibilitychange'))
      await vi.advanceTimersByTimeAsync(60_000)
      expect(getServiceMetrics).toHaveBeenCalledTimes(1)

      state = 'visible'
      document.dispatchEvent(new Event('visibilitychange'))
      await flushPromises()
      expect(getServiceMetrics).toHaveBeenCalledTimes(2)
    } finally {
      vi.useRealTimers()
      Reflect.deleteProperty(document, 'visibilityState')
    }
  })

  it('pod가 둘 이상이면 앱 합계와 pod별 범례를 보여준다', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('앱 합계')
    expect(wrapper.text()).toContain('sales-abc')
    expect(wrapper.text()).toContain('sales-xyz')
  })

  it('기간과 환경을 바꾸면 그 조건으로 다시 불러온다', async () => {
    await mountView()

    buttonByText('7일')?.click()
    await flushPromises()
    buttonByText('DEV')?.click()
    await flushPromises()

    expect(getServiceMetrics).toHaveBeenCalledWith(12, 'PROD', '7d')
    expect(getServiceMetrics).toHaveBeenLastCalledWith(12, 'DEV', '7d')
  })

  it('환경을 바꾸면 새 지표가 올 때까지 이전 환경의 차트를 보이지 않는다', async () => {
    const wrapper = await mountView()
    expect(wrapper.text()).toContain('12.4')

    vi.mocked(getServiceMetrics).mockReturnValue(new Promise(() => {}))
    buttonByText('DEV')?.click()
    await flushPromises()

    expect(wrapper.text()).not.toContain('12.4')
  })

  it('지표 조회가 실패하면 다시 시도하라고 안내한다', async () => {
    vi.mocked(getServiceMetrics).mockRejectedValue(
      new ApiError(502, 'ERR-COMMON-07', '외부 시스템 오류', 'trace-1'),
    )
    const wrapper = await mountView()

    expect(wrapper.find('[role="alert"]').text()).toContain('trace-1')
  })

  it('백엔드가 없는 앱이면 리소스 탭이 없고 지표를 부르지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, type: 'STATIC_WEBSITE' })
    const wrapper = await mountView()

    expect(wrapper.text()).not.toContain('리소스')
    expect(getServiceMetrics).not.toHaveBeenCalled()
  })
})

describe('ServiceDetailView 오류 탭', () => {
  it('오류 탭을 열면 그때 오류를 불러와 5xx 합계·그래프와 최근 오류 로그를 보여준다', async () => {
    const wrapper = await mountView()
    expect(getServiceErrors).not.toHaveBeenCalled()

    await openTab(wrapper, '오류')

    expect(getServiceErrors).toHaveBeenCalledWith(12, 'PROD', '24h')
    expect(wrapper.text()).toContain('1,356건')
    expect(wrapper.find('svg[aria-label^="5xx 건수 그래프"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('GET /api/v1/sales upstream timeout')
    expect(wrapper.text()).toContain('TypeError: data is undefined')
    // 오류 시각은 다른 화면의 일시처럼 시·분까지만 보여 준다.
    expect(wrapper.text()).toContain('10.19 13:58')
    expect(wrapper.text()).not.toContain('13:58:10')
  })

  it('5xx 그래프는 상태 코드별 건수를, 그 아래 ERROR 로그 그래프는 오류 로그 건수를 보여 주고 점마다 건수를 툴팁으로 보여 준다', async () => {
    const wrapper = await mountView()

    await openTab(wrapper, '오류')

    const [errorsFigure, logsFigure] = wrapper.findAll('.tab-panel figure.chart-figure')
    expect(errorsFigure?.find('figcaption').text()).toContain('5xx 건수')
    expect(errorsFigure?.find('figcaption').text()).toContain('500 1,300')
    expect(errorsFigure?.find('figcaption').text()).toContain('503 56')
    expect(errorsFigure?.find('path.chart-line--error').exists()).toBe(true)
    expect(logsFigure?.find('figcaption').text()).toContain('ERROR 로그 건수')
    expect(logsFigure?.find('figcaption').text()).toContain('7건')
    expect(logsFigure?.find('svg[aria-label^="ERROR 로그 건수 그래프"]').exists()).toBe(true)
    expect(logsFigure?.find('path.chart-line--error-log').exists()).toBe(true)

    // 두 점 중 오른쪽 끝에 마우스를 올리면 그 점의 건수가 보인다. 5xx는 상태 코드별로 보인다.
    async function hoverRightEnd(figure: typeof errorsFigure) {
      const plot = figure!.find('.error-chart__plot')
      vi.spyOn(plot.element, 'getBoundingClientRect').mockReturnValue({
        left: 0,
        width: 100,
      } as DOMRect)
      await plot.trigger('mousemove', { clientX: 100 })
      return plot
    }
    const errorsPlot = await hoverRightEnd(errorsFigure)
    expect(errorsFigure?.find('.error-chart__tooltip').text()).toContain('10.19 13:55')
    expect(errorsFigure?.find('.error-chart__tooltip').text()).toContain(
      '5xx 42건 · 500 40 · 503 2',
    )
    expect(logsFigure?.find('.error-chart__tooltip').exists()).toBe(false)

    await hoverRightEnd(logsFigure)
    expect(logsFigure?.find('.error-chart__tooltip').text()).toContain('ERROR 로그 4건')
    expect(errorsFigure?.find('.error-chart__tooltip').exists()).toBe(false)

    await errorsPlot.trigger('mouseleave')
    expect(wrapper.find('.error-chart__tooltip').exists()).toBe(false)
  })

  it('오류 로그 건수만 실패하면 그 자리에 안내하고 5xx 그래프는 보여준다', async () => {
    vi.mocked(getServiceErrors).mockResolvedValue({
      ...ERRORS,
      totalErrorLogs: null,
      errorLogPoints: [],
      warnings: [{ source: 'LOG_COUNTS', message: '오류 로그 건수를 가져오지 못했습니다.' }],
    })
    const wrapper = await mountView()

    await openTab(wrapper, '오류')

    expect(wrapper.text()).toContain('오류 로그 건수를 가져오지 못했습니다.')
    expect(wrapper.find('path.chart-line--error').exists()).toBe(true)
    expect(wrapper.find('path.chart-line--error-log').exists()).toBe(false)
  })

  it('리소스 탭에서 고른 환경과 기간으로 오류를 불러온다', async () => {
    const wrapper = await mountView()
    buttonByText('7일')?.click()
    buttonByText('DEV')?.click()
    await flushPromises()

    await openTab(wrapper, '오류')

    expect(getServiceErrors).toHaveBeenLastCalledWith(12, 'DEV', '7d')
  })

  it('백엔드가 없는 앱은 오류 탭부터 보여주고 5xx 건수는 해당 없음으로 둔다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, type: 'STATIC_WEBSITE' })
    vi.mocked(getServiceErrors).mockResolvedValue({
      ...ERRORS,
      total5xx: null,
      total5xxByStatus: null,
      points: [],
    })
    const wrapper = await mountView()

    expect(getServiceErrors).toHaveBeenCalledWith(12, 'PROD', '24h')
    expect(wrapper.text()).toContain('해당 없음')
    expect(wrapper.text()).toContain('TypeError: data is undefined')
  })

  it('5xx 건수만 실패하면 건수 자리에 안내하고 로그는 보여준다', async () => {
    vi.mocked(getServiceErrors).mockResolvedValue({
      ...ERRORS,
      total5xx: null,
      total5xxByStatus: null,
      points: [],
      warnings: [{ source: 'COUNTS', message: '5xx 건수를 가져오지 못했습니다.' }],
    })
    const wrapper = await mountView()

    await openTab(wrapper, '오류')

    expect(wrapper.text()).toContain('5xx 건수를 가져오지 못했습니다.')
    expect(wrapper.text()).toContain('GET /api/v1/sales upstream timeout')
  })

  it('오류 조회가 실패하면(502) 다시 시도 안내와 문의 코드를 보여준다', async () => {
    vi.mocked(getServiceErrors).mockRejectedValue(
      new ApiError(502, 'ERR-COMMON-07', '외부 시스템 오류', 'trace-9'),
    )
    const wrapper = await mountView()

    await openTab(wrapper, '오류')

    expect(wrapper.text()).toContain('잠시 후 다시 시도해 주세요.')
    expect(wrapper.text()).toContain('trace-9')
  })
})

describe('ServiceDetailView 활용도 탭', () => {
  function buttonIn(wrapper: Awaited<ReturnType<typeof mountView>>, text: string) {
    return wrapper.findAll('button').find((button) => button.text() === text)
  }

  it('활용도 탭을 열면 그때 전체 30일 활용도를 불러와 사용자 수·평균·가장 많은 날·마지막 접속·일별 막대를 보여준다', async () => {
    const wrapper = await mountView()
    expect(getServiceUsage).not.toHaveBeenCalled()

    await openTab(wrapper, '활용도')

    expect(getServiceUsage).toHaveBeenCalledWith(12, '30d', null)
    expect(wrapper.text()).toContain('133명')
    expect(wrapper.text()).toContain('10.18 18:03')
    // (12 + 0 + 61) ÷ 3일
    expect(wrapper.text()).toContain('24.3명')
    expect(wrapper.text()).toContain('10.18 · 61명')
    expect(wrapper.text()).toContain('평균 24.3명')
    // 가장 큰 값 61명을 덮는 눈금: 0·50·100명
    expect(wrapper.text()).toContain('50명')
    expect(wrapper.text()).toContain('100명')
    const days = wrapper.findAll('[data-usage-day]')
    expect(days).toHaveLength(3)
    expect(days[0]?.find('title').text()).toBe('10.16(금) 12명')
  })

  it('막대가 7개 이하면 매일 날짜·요일과 막대 위 숫자를 적고, 0명인 날도 바닥에 표시한다', async () => {
    const wrapper = await mountView()

    await openTab(wrapper, '활용도')

    // 좁은 화면에서도 겹치지 않게 날짜 아래 줄에 요일을 적습니다.
    const ticks = Array.from(wrapper.find('[data-usage-ticks]').element.children).map((tick) =>
      Array.from(tick.children).map((line) => line.textContent),
    )
    expect(ticks).toEqual([
      ['10.16', '(금)'],
      ['10.17', '(토)'],
      ['10.18', '(일)'],
    ])
    expect(wrapper.text()).toContain('12명')
    expect(wrapper.text()).toContain('0명')
    // 막대마다 보이는 막대와 마우스를 올리는 칸이 하나씩 있고, 0명인 날도 막대(회색 줄)를 그립니다.
    expect(wrapper.findAll('.usage-chart rect')).toHaveLength(6)
  })

  it('막대가 많으면 월요일마다 날짜를 적고, 마우스를 올린 날의 인원을 툴팁으로 보여준다', async () => {
    // 09.28(월)부터 30일
    const days = Array.from({ length: 30 }, (_, index) => {
      const date = new Date(2026, 8, 28 + index)
      const iso = `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
      return { date: iso, userCount: index % 7 }
    })
    vi.mocked(getServiceUsage).mockResolvedValue({ ...USAGE, days })
    const wrapper = await mountView()

    await openTab(wrapper, '활용도')

    const ticks = Array.from(wrapper.find('[data-usage-ticks]').element.children)
    expect(ticks.map((tick) => tick.textContent?.trim())).toEqual([
      '09.28',
      '10.05',
      '10.12',
      '10.19',
      '10.26',
    ])
    expect(wrapper.find('[role="tooltip"]').exists()).toBe(false)

    await wrapper.findAll('[data-usage-day]')[2]?.trigger('mouseenter')

    expect(wrapper.find('[role="tooltip"]').text()).toBe('09.30(수) 2명')
  })

  it('환경과 기간을 바꾸면 그 조건으로 다시 불러온다', async () => {
    const wrapper = await mountView()
    await openTab(wrapper, '활용도')

    await buttonIn(wrapper, 'PROD')?.trigger('click')
    await flushPromises()
    await buttonIn(wrapper, '7일')?.trigger('click')
    await flushPromises()

    expect(getServiceUsage).toHaveBeenCalledWith(12, '30d', 'PROD')
    expect(getServiceUsage).toHaveBeenLastCalledWith(12, '7d', 'PROD')
  })

  it('기간에 접속이 없으면 막대 대신 안내를 보여준다', async () => {
    vi.mocked(getServiceUsage).mockResolvedValue({
      ...USAGE,
      lastAccessedAt: null,
      totalUsers: 0,
      days: USAGE.days.map((day) => ({ ...day, userCount: 0 })),
    })
    const wrapper = await mountView()

    await openTab(wrapper, '활용도')

    expect(wrapper.text()).toContain('이 기간에 접속이 없습니다.')
    expect(wrapper.text()).toContain('접속 없음')
    expect(wrapper.findAll('[data-usage-day]')).toHaveLength(0)
  })

  it('현업자면(403) 관리자·승인자만 볼 수 있다고 안내한다', async () => {
    vi.mocked(getServiceUsage).mockRejectedValue(
      new ApiError(403, 'ERR-COMMON-03', '요청한 자원에 대한 접근 권한이 없습니다.'),
    )
    const wrapper = await mountView()

    await openTab(wrapper, '활용도')

    expect(wrapper.text()).toContain('활용도는 관리자·승인자만 볼 수 있습니다.')
  })
})

describe('ServiceDetailView 제목 옆 운영 동작 버튼', () => {
  /** 팝오버(x-tooltip)는 body로 옮겨 그려지고, 대상의 aria-describedby로 이어집니다. */
  function popoverOf(label: string): HTMLElement | null {
    const anchor = buttonByText(label)?.closest<HTMLElement>('.service-action')
    const id = anchor?.getAttribute('aria-describedby')
    return id ? document.getElementById(id) : null
  }

  it('운영 동작을 이름이 aria-label인 아이콘 버튼으로 그리고, 위치 표시 아래 줄에 둔다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      allowedActions: ['CHANGE_OWNER', 'EXTEND', 'STOP', 'DELETE'],
    })
    const wrapper = await mountView()

    const buttons = wrapper.findAll('.page-header__actions .x-icon-button')
    expect(buttons.map((button) => button.attributes('aria-label'))).toEqual([
      '담당 현업자 변경',
      '실패한 release 정리',
      '사용 기간 연장',
      '서비스 중단',
      '서비스 삭제',
    ])
    expect(buttons.every((button) => button.text() === '')).toBe(true)
    // 브라우저 기본 말풍선은 팝오버와 겹치므로 두지 않습니다.
    expect(buttons.every((button) => !button.attributes('title'))).toBe(true)
    expect(buttons.map((button) => button.classes('x-icon-button--error'))).toEqual([
      false,
      false,
      false,
      true,
      true,
    ])
    expect(buttons[2]?.classes()).toContain('x-icon-button--primary')
    // 위치 표시는 제목 줄 오른쪽에, 버튼은 그 아래 줄에 둡니다.
    expect(wrapper.find('.x-header__breadcrumb').exists()).toBe(true)
    expect(wrapper.find('.x-header .x-icon-button').exists()).toBe(false)
  })

  it('마우스를 올리거나 포커스하면 버튼 아래에 같은 이름의 팝오버를 띄운다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      allowedActions: ['EXTEND', 'STOP'],
    })
    await mountView()

    const extend = popoverOf('사용 기간 연장')
    const stop = popoverOf('서비스 중단')
    expect(extend?.textContent?.trim()).toBe('사용 기간 연장')
    expect(extend?.classList).toContain('x-tooltip-float--bottom')
    // 오른쪽 끝 버튼은 팝오버 오른쪽 끝을 버튼에 맞춥니다.
    expect(stop?.classList).toContain('x-tooltip-float--bottom-end')

    const anchor = buttonByText('사용 기간 연장')!.closest('.service-action')!
    anchor.dispatchEvent(new MouseEvent('mouseenter'))
    await flushPromises()
    expect(extend?.style.display).not.toBe('none')
    anchor.dispatchEvent(new MouseEvent('mouseleave'))
    await flushPromises()
    expect(extend?.style.display).toBe('none')

    buttonByText('서비스 중단')!.focus()
    await flushPromises()
    expect(stop?.style.display).not.toBe('none')
  })

  it('아이콘 버튼을 누르면 같은 확인 대화상자를 연다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      allowedActions: ['EXTEND', 'STOP'],
    })
    await mountView()

    await openDialog('사용 기간 연장')
    expect(document.body.textContent).toContain('의 사용 기한을 지금부터 90일 뒤로 바꿉니다.')
  })

  it('누를 수 없는 버튼도 감싼 자리에 마우스를 올리면 팝오버로 이름을 보여 준다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      allowedActions: ['STOP'],
      currentOperation: {
        operation: 'STOP',
        status: 'IN_PROGRESS',
        startedAt: '2026-10-19T14:02:11+09:00',
        actor: null,
      },
    })
    await mountView()

    const stop = buttonByText('서비스 중단')!
    expect(stop.disabled).toBe(true)
    expect(buttonByText('실패한 release 정리')?.disabled).toBe(true)
    const anchor = stop.closest('.service-action')!
    expect(anchor.classList).toContain('service-action--disabled')
    anchor.dispatchEvent(new MouseEvent('mouseenter'))
    await flushPromises()
    expect(popoverOf('서비스 중단')?.style.display).not.toBe('none')
    expect(popoverOf('서비스 중단')?.textContent?.trim()).toBe('서비스 중단')
  })
})

describe('ServiceDetailView 담당 현업자 변경', () => {
  const CHANGEABLE: ServiceDetail = { ...DETAIL, allowedActions: ['STOP', 'CHANGE_OWNER'] }
  const CANDIDATES = [
    {
      memberId: 7,
      name: '박민수',
      email: 'a12345@example.invalid',
      employeeNo: null,
      department: null,
    },
    {
      memberId: 21,
      name: '김철수',
      email: 'b54321@example.invalid',
      employeeNo: null,
      department: null,
    },
  ]

  async function searchFor(keyword: string) {
    buttonByText('담당 현업자 변경')?.click()
    await flushPromises()
    const input = document.querySelector<HTMLInputElement>('#owner-keyword')
    if (!input) throw new Error('검색어 입력칸이 없습니다')
    input.value = keyword
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    buttonByText('검색')?.click()
    await flushPromises()
  }

  function candidate(text: string) {
    return Array.from(document.querySelectorAll('button')).find((button) =>
      button.textContent?.includes(text),
    )
  }

  beforeEach(() => {
    vi.mocked(getServiceDetail).mockResolvedValue(CHANGEABLE)
    vi.mocked(searchMembers).mockResolvedValue(CANDIDATES)
  })

  it('할 수 있는 동작에 담당 변경이 있을 때만 버튼을 그린다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(DETAIL)
    await mountView()

    expect(buttonByText('담당 현업자 변경')).toBeUndefined()
  })

  it('검색한 회원을 고르면 담당자를 바꾸고 결과를 알린 뒤 상세와 이력을 다시 불러온다', async () => {
    vi.mocked(changeOwner).mockResolvedValue({
      projectId: 12,
      owner: {
        memberId: 21,
        name: '김철수',
        employeeNo: null,
        department: null,
        retired: false,
      },
    })
    const wrapper = await mountView()
    await searchFor('김')

    expect(searchMembers).toHaveBeenCalledWith('김')
    expect(candidate('박민수 · a12345@example.invalid')?.disabled).toBe(true)
    expect(candidate('박민수 · a12345@example.invalid')?.textContent).toContain('지금 담당자')

    candidate('김철수 · b54321@example.invalid')?.click()
    await flushPromises()
    buttonByText('변경')?.click()
    await flushPromises()

    expect(changeOwner).toHaveBeenCalledWith(12, 21)
    expect(wrapper.text()).toContain('새 담당자: 김철수')
    expect(wrapper.text()).not.toContain('아직 바뀌지 않고')
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
    expect(getLifecycleEvents).toHaveBeenCalledTimes(2)
  })

  it('검색어 없이 검색하면 안내하고 부르지 않는다', async () => {
    await mountView()
    await searchFor('  ')

    expect(searchMembers).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('이름·사번·부서·이메일을 입력하세요.')
  })

  it('서버가 고를 수 없는 회원이라고 하면(400) 대화상자 안에 이유를 보여준다', async () => {
    vi.mocked(changeOwner).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '잘못된 요청입니다.', null, [
        { field: 'ownerId', reason: '퇴사한 회원은 담당자로 정할 수 없습니다.' },
      ]),
    )
    await mountView()
    await searchFor('김')
    candidate('김철수 · b54321@example.invalid')?.click()
    await flushPromises()

    buttonByText('변경')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('퇴사한 회원은 담당자로 정할 수 없습니다.')
    expect(buttonByText('변경')).toBeDefined()
  })

  it('중지됐거나 다른 작업이 시작됐으면(409) 대화상자를 닫고 화면 위쪽에 이유를 알린다', async () => {
    vi.mocked(changeOwner).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-01', '지금 상태에서는 할 수 없는 작업입니다.'),
    )
    const wrapper = await mountView()
    await searchFor('김')
    candidate('김철수 · b54321@example.invalid')?.click()
    await flushPromises()

    buttonByText('변경')?.click()
    await flushPromises()

    expect(buttonByText('변경')).toBeUndefined()
    expect(wrapper.text()).toContain('지금 상태에서는 할 수 없는 작업입니다.')
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
  })

  it('배포 플랫폼이 실패하면(502) 담당자를 그대로 두었다고 안내한다', async () => {
    vi.mocked(changeOwner).mockRejectedValue(
      new ApiError(502, 'ERR-COMMON-07', '외부 시스템 오류', 'trace-7'),
    )
    await mountView()
    await searchFor('김')
    candidate('김철수 · b54321@example.invalid')?.click()
    await flushPromises()

    buttonByText('변경')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('담당자를 바꾸지 못해 그대로 두었습니다.')
    expect(document.body.textContent).toContain('trace-7')
  })
})

describe('ServiceDetailView 영구 삭제', () => {
  it('중단 앱의 삭제는 복구 불가를 안내하고 사유 확인 후 요청한다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      status: 'STOPPED',
      allowedActions: ['RESTART', 'DELETE'],
    })
    vi.mocked(deleteService).mockResolvedValue(started(12, 'DISPOSE'))
    const wrapper = await mountView()
    await openDialog('서비스 삭제')
    expect(document.body.textContent).toContain('삭제 후에는 복구할 수 없습니다.')
    buttonByText('영구 삭제')?.click()
    await flushPromises()
    expect(deleteService).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('삭제 사유를 입력하세요.')
    await typeReason('  업무 종료  ')
    buttonByText('영구 삭제')?.click()
    await flushPromises()
    expect(deleteService).toHaveBeenCalledWith(12, '업무 종료')
    expect(wrapper.text()).toContain('영구 삭제를 시작했습니다.')
  })

  it('삭제 권한이 없는 앱에는 삭제 버튼을 그리지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, allowedActions: ['STOP'] })
    await mountView()
    expect(buttonByText('서비스 삭제')).toBeUndefined()
  })
})

describe('ServiceDetailView 서비스 중지', () => {
  it('할 수 있는 동작에 중지가 없으면 중지 버튼을 그리지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, allowedActions: [] })
    await mountView()

    expect(buttonByText('서비스 중단')).toBeUndefined()
  })

  it('심사 중인 앱만 심사 요청 자동 취소를 안내한다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, reviewing: true })
    await mountView()
    await openStopDialog()

    expect(document.body.textContent).toContain('진행 중인 공개 심사 요청은 자동 취소됩니다.')
  })

  it('사유 없이 중지하면 입력 안내를 보여주고 요청하지 않는다', async () => {
    await mountView()
    await openStopDialog()

    buttonByText('중단')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('중단 사유를 입력하세요.')
    expect(stopService).not.toHaveBeenCalled()
  })

  it('사유와 함께 중지하면 요청하고 처리 이력과 상세를 다시 불러온다', async () => {
    vi.mocked(stopService).mockResolvedValue({
      projectId: 12,
      operation: 'STOP',
      status: 'IN_PROGRESS',
      eventId: 1,
      startedAt: '2026-10-19T14:02:11+09:00',
    })
    const wrapper = await mountView()
    vi.mocked(getLifecycleEvents).mockResolvedValue({ items: [STARTED], page: 1, totalCount: 1 })
    await openStopDialog()
    await typeReason('  사용 부서 요청  ')

    buttonByText('중단')?.click()
    await flushPromises()

    expect(stopService).toHaveBeenCalledWith(12, '사용 부서 요청')
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('중단을 시작했습니다.')
    expect(wrapper.text()).toContain('작업 진행 중')
    expect(buttonByText('서비스 중단')?.disabled).toBe(true)
  })

  it('이미 다른 작업이 진행 중이면(409) 서버 메시지를 보여준다', async () => {
    vi.mocked(stopService).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-01', '현재 상태에서 수행할 수 없는 작업입니다.'),
    )
    await mountView()
    await openStopDialog()
    await typeReason('사용 부서 요청')

    buttonByText('중단')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('현재 상태에서 수행할 수 없는 작업입니다.')
  })

  it('서버가 사유를 거절하면(400) 입력칸 아래에 이유를 보여준다', async () => {
    vi.mocked(stopService).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '잘못된 요청입니다.', null, [
        { field: 'reason', reason: '크기가 0에서 500 사이여야 합니다' },
      ]),
    )
    await mountView()
    await openStopDialog()
    await typeReason('사용 부서 요청')

    buttonByText('중단')?.click()
    await flushPromises()

    expect(document.querySelector('#action-reason-error')?.textContent).toContain(
      '크기가 0에서 500 사이여야 합니다',
    )
  })
})

function started(projectId: number, operation: OperationStarted['operation']): OperationStarted {
  return {
    projectId,
    operation,
    status: 'IN_PROGRESS',
    eventId: 2,
    startedAt: '2026-10-19T14:02:11+09:00',
  }
}

function event(type: LifecycleEvent['type'], eventId: number): LifecycleEvent {
  return { ...STARTED, eventId, type, detail: null }
}

describe('ServiceDetailView 재시작', () => {
  const STOPPED_DETAIL: ServiceDetail = {
    ...DETAIL,
    status: 'STOPPED',
    allowedActions: ['RESTART'],
  }

  it('할 수 있는 동작에 있는 버튼만 그린다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
    await mountView()

    expect(buttonByText('서비스 복구')).toBeDefined()
    expect(buttonByText('서비스 중단')).toBeUndefined()
    expect(buttonByText('사용 기간 연장')).toBeUndefined()
  })

  it('재시작 전 점검에서 막히면 복구 버튼을 막고 환경마다 이유와 할 일을 안내 상자로 보여 준다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
    vi.mocked(getRestartCheck).mockResolvedValue({
      ready: false,
      blockers: [
        {
          env: 'DEV',
          reason: '관리자가 중단한 뒤 확인용 주소에서 정상으로 뜬 확인용 배포가 없습니다.',
          action: '담당자가 문제를 고쳐 확인용 배포를 성공시킨 뒤 재시작해야 합니다.',
        },
      ],
    })
    const wrapper = await mountView()

    expect(getRestartCheck).toHaveBeenCalledWith(12)
    expect(buttonByText('서비스 복구')?.disabled).toBe(true)
    const box = wrapper.get('[data-testid="restart-blockers"]')
    expect(box.classes()).toContain('notice-box--warning')
    expect(box.find('.notice-box__text').text()).toBe(
      '복구하기 전에 할 일이 있어 서비스 복구 버튼을 막았습니다.',
    )
    const items = box.findAll('.notice-box__details li')
    expect(items[0]!.find('b').text()).toBe('확인용 주소')
    expect(items[0]!.find('span').text()).toBe(
      '관리자가 중단한 뒤 확인용 주소에서 정상으로 뜬 확인용 배포가 없습니다. 담당자가 문제를 고쳐 확인용 배포를 성공시킨 뒤 재시작해야 합니다.',
    )
  })

  it('확인용 배포가 성공해 점검을 통과하면 복구 버튼을 켜고, 점검을 못 받아도 막지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
    const wrapper = await mountView()
    expect(buttonByText('서비스 복구')?.disabled).toBe(false)
    expect(wrapper.find('[data-testid="restart-blockers"]').exists()).toBe(false)

    vi.mocked(getRestartCheck).mockRejectedValue(
      new ApiError(502, 'ERR-COMMON-07', '외부 시스템 오류'),
    )
    wrapper.unmount()
    await mountView()
    expect(buttonByText('서비스 복구')?.disabled).toBe(false)
  })

  it('복구할 수 없는 앱은 재시작 전 점검을 묻지 않는다', async () => {
    await mountView()
    expect(getRestartCheck).not.toHaveBeenCalled()
  })

  it('재시작은 사유 없이 확인만 받고 요청한다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
    vi.mocked(restartService).mockResolvedValue(started(12, 'RESTART'))
    const wrapper = await mountView()
    await openDialog('서비스 복구')

    expect(document.querySelector('#action-reason')).toBeNull()
    buttonByText('복구')?.click()
    await flushPromises()

    expect(restartService).toHaveBeenCalledWith(12)
    expect(wrapper.text()).toContain('복구를 요청했습니다.')
  })

  it('재시작 전 점검에서 띄울 수 없는 환경이 있으면(409 ERR-SVC-03) 환경마다 이유와 할 일을 보여 준다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
    vi.mocked(restartService).mockRejectedValue(
      new ApiError(
        409,
        'ERR-SVC-03',
        '재시작 전 점검에서 띄울 수 없는 환경이 있어 재시작하지 않았습니다.',
        null,
        [{ field: 'DEV', reason: '테스트 DB가 없습니다. 확인용 배포를 다시 해야 합니다.' }],
      ),
    )
    const wrapper = await mountView()
    await openDialog('서비스 복구')

    buttonByText('복구')?.click()
    await flushPromises()

    const alert = wrapper.find('[role="alert"]')
    expect(alert.find('.notice-box__text').text()).toBe(
      '재시작 전 점검에서 띄울 수 없는 환경이 있어 재시작하지 않았습니다.',
    )
    const items = alert.findAll('.notice-box__details li')
    expect(items).toHaveLength(1)
    expect(items[0]!.find('b').text()).toBe('확인용 주소')
    expect(items[0]!.find('span').text()).toBe(
      '테스트 DB가 없습니다. 확인용 배포를 다시 해야 합니다.',
    )
  })

  it('재시작이 실패하면 실패 단계를 확인하라고 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      vi.mocked(getServiceDetail).mockResolvedValue(STOPPED_DETAIL)
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('RESTART_STARTED', 2)],
        page: 1,
        totalCount: 1,
      })
      const wrapper = await mountView()
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('RESTART_FAILED', 3), event('RESTART_STARTED', 2)],
        page: 1,
        totalCount: 2,
      })
      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.find('[role="alert"]').text()).toBe(
        '복구하지 못했습니다. 처리 이력에서 실패 단계를 확인하세요.',
      )
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('ServiceDetailView 백업 복구', () => {
  const DISPOSED_DETAIL: ServiceDetail = {
    ...DETAIL,
    status: 'DISPOSED',
    allowedActions: ['RESTORE'],
  }

  it('비활성 앱은 백업으로 복구 버튼만 그리고, 확인만 받고 요청한다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(DISPOSED_DETAIL)
    vi.mocked(restoreService).mockResolvedValue(started(12, 'RESTORE'))
    const wrapper = await mountView()

    expect(buttonByText('서비스 복구')).toBeUndefined()
    await openDialog('백업으로 복구')
    expect(document.body.textContent).toContain('재시작하면 다시 쓸 수 있습니다')
    expect(document.querySelector('#action-reason')).toBeNull()
    buttonByText('복구')?.click()
    await flushPromises()

    expect(restoreService).toHaveBeenCalledWith(12)
    expect(wrapper.text()).toContain('백업 복구를 요청했습니다.')
  })
})

describe('ServiceDetailView 사용 기간 연장', () => {
  const EXTENDABLE: ServiceDetail = { ...DETAIL, allowedActions: ['EXTEND', 'STOP'] }

  it('확인을 받고 연장한 뒤 결과를 알리고 상세를 다시 불러온다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(EXTENDABLE)
    vi.mocked(extendService).mockResolvedValue({
      projectId: 12,
      expiresAt: '2027-01-21T15:00:00+09:00',
    })
    const wrapper = await mountView()
    await openDialog('사용 기간 연장')

    expect(document.querySelector('#action-reason')).toBeNull()
    buttonByText('연장')?.click()
    await flushPromises()

    expect(extendService).toHaveBeenCalledWith(12)
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[role="status"]').text()).toBe('사용 기간을 90일 연장했습니다.')
  })

  it('중지가 이미 시작됐으면(409) 서버 메시지를 보여준다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue(EXTENDABLE)
    vi.mocked(extendService).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-01', '현재 상태에서 수행할 수 없는 작업입니다.'),
    )
    await mountView()
    await openDialog('사용 기간 연장')
    buttonByText('연장')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('현재 상태에서 수행할 수 없는 작업입니다.')
  })
})

describe('ServiceDetailView 작업 진행 판단과 거절', () => {
  it('진행 중에 담당 변경 기록이 맨 위에 와도 작업이 끝날 때까지 다시 불러오고 결과를 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('OWNER_CHANGED', 3), event('STOP_STARTED', 2)],
        page: 1,
        totalCount: 2,
      })
      const wrapper = await mountView()
      expect(wrapper.text()).toContain('작업 진행 중')

      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('STOPPED', 4), event('OWNER_CHANGED', 3), event('STOP_STARTED', 2)],
        page: 1,
        totalCount: 3,
      })
      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.find('[role="status"]').text()).toBe('중단을 마쳤습니다.')
    } finally {
      vi.useRealTimers()
    }
  })

  it('작업이 끝난 뒤 상세를 다시 불러오다 실패해도 상세와 결과 안내를 지우지 않는다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('STOP_STARTED', 2)],
        page: 1,
        totalCount: 1,
      })
      const wrapper = await mountView()

      vi.mocked(getServiceDetail).mockRejectedValue(
        new ApiError(502, 'ERR-COMMON-07', '외부 시스템 오류', 'trace-9'),
      )
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('STOPPED', 3), event('STOP_STARTED', 2)],
        page: 1,
        totalCount: 2,
      })
      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.text()).toContain('데이터 API')
      expect(wrapper.find('[role="status"]').text()).toBe('중단을 마쳤습니다.')
      expect(wrapper.text()).toContain('최신 상세를 불러오지 못해 이전 내용을 보여 줍니다.')
    } finally {
      vi.useRealTimers()
    }
  })

  it('삭제가 끝나 최종 정리 기록이 맨 위에 와도 삭제 완료를 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      vi.mocked(getServiceDetail).mockResolvedValue({ ...DETAIL, status: 'STOPPED' })
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('DISPOSE_STARTED', 2)],
        page: 1,
        totalCount: 1,
      })
      const wrapper = await mountView()

      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [event('PURGED', 4), event('DISPOSED', 3), event('DISPOSE_STARTED', 2)],
        page: 1,
        totalCount: 3,
      })
      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.find('[role="status"]').text()).toBe('서비스와 전용 리소스를 삭제했습니다.')
    } finally {
      vi.useRealTimers()
    }
  })

  it('다른 작업이 먼저 시작됐으면(409) 대화상자를 닫고 화면 위쪽에 이유를 알린다', async () => {
    vi.mocked(stopService).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-01', '현재 상태에서 수행할 수 없는 작업입니다.'),
    )
    const wrapper = await mountView()
    await openStopDialog()
    await typeReason('사용 부서 요청')

    buttonByText('중단')?.click()
    await flushPromises()

    expect(document.querySelector('[role="alertdialog"]')).toBeNull()
    expect(wrapper.find('[role="alert"]').text()).toBe('현재 상태에서 수행할 수 없는 작업입니다.')
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
  })

  it('상세를 받는 동안 화면 모양의 스켈레톤을 두고, 받으면 내용으로 바꾼다', async () => {
    let resolve!: (detail: ServiceDetail) => void
    vi.mocked(getServiceDetail).mockImplementationOnce(
      () => new Promise((done) => (resolve = done)),
    )
    const wrapper = await mountView()

    const loading = wrapper.get('[aria-busy="true"]')
    expect(loading.get('[role="status"]').text()).toBe('서비스를 불러오는 중')
    expect(loading.findAll('.x-skeleton').length).toBeGreaterThan(0)

    resolve(DETAIL)
    await flushPromises()
    expect(wrapper.find('[data-loading]').exists()).toBe(false)
    expect(wrapper.get('h2').text()).toBe(DETAIL.name)
  })
})

describe('ServiceDetailView 실패한 release 정리', () => {
  it('확인을 받고 정리한 뒤 되돌린 release를 알리고 상세를 다시 불러온다', async () => {
    vi.mocked(revertDevRelease).mockResolvedValue({
      projectId: 12,
      revertedFrom: '12-r2',
      revertedTo: '12-r1',
    })
    const wrapper = await mountView()
    await openDialog('실패한 release 정리')

    expect(document.body.textContent).toContain('마지막으로 정상 기동한 release로 되돌립니다')
    buttonByText('정리')?.click()
    await flushPromises()

    expect(revertDevRelease).toHaveBeenCalledWith(12)
    const status = wrapper.get('.notice-box--success')
    expect(status.text()).toBe(
      '확인용 주소를 마지막으로 정상 기동한 release(12-r1)로 되돌렸습니다. 정리한 release: 12-r2',
    )
    expect(getServiceDetail).toHaveBeenCalledTimes(2)
  })

  it('배포 플랫폼이 거절하면(409 ERR-SVC-04) 그 이유를 거절 안내 상자로 보여 준다', async () => {
    vi.mocked(revertDevRelease).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-04', '실패한 release를 정리하지 않았습니다.', null, [
        { field: 'ERR-DEP-15', reason: '정리할 실패한 release가 없습니다.' },
      ]),
    )
    const wrapper = await mountView()
    await openDialog('실패한 release 정리')
    buttonByText('정리')?.click()
    await flushPromises()

    const alert = wrapper.get('[role="alert"]')
    expect(alert.classes()).toContain('notice-box--error')
    expect(alert.find('.notice-box__text').text()).toBe('정리할 실패한 release가 없습니다.')
  })

  it('확인용 주소가 없거나 관리할 수 없는 앱에는 버튼을 그리지 않는다', async () => {
    vi.mocked(getServiceDetail).mockResolvedValue({
      ...DETAIL,
      environments: DETAIL.environments.filter((env) => env.env === 'PROD'),
    })
    await mountView()
    expect(buttonByText('실패한 release 정리')).toBeUndefined()
  })
})
