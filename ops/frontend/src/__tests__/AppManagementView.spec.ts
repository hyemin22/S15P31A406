import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import AppManagementView from '@/views/AppManagementView.vue'
import XDropdown from '@/components/x/XDropdown.vue'
import { ApiError } from '@/api/client'
import type * as appApi from '@/api/app'
import { getAdminApps, type AdminApp } from '@/api/app'

// 배포 포털에서 옮긴 앱 관리 화면(S15P31A406-306). 앱을 누르면 배포 포털의 앱 상세로 갑니다.
vi.mock('@/api/app', async (importOriginal) => ({
  ...(await importOriginal<typeof appApi>()),
  getAdminApps: vi.fn<typeof appApi.getAdminApps>(),
}))

const PORTAL = 'https://portal.example.invalid'

const PENDING: AdminApp = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  category: 'DASHBOARD',
  status: 'OPERATING',
  stage: 'PENDING_REVIEW',
  devDeployed: true,
  owner: { memberId: 11, name: '홍길동' },
  repoUrl: 'gscode-apps/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.invalid/gscode-apps/sales-dashboard',
  createdAt: '2026-10-01T09:00:00+09:00',
  updatedAt: '2026-10-20T14:05:00+09:00',
}
const CHECKING: AdminApp = {
  ...PENDING,
  projectId: 4,
  name: '출장 신청',
  domain: 'trip-form',
  category: 'ETC',
  status: 'DEVELOPING',
  stage: 'DEVELOPING',
  owner: { memberId: 12, name: '김현업' },
  repoUrl: null,
  repoWebUrl: null,
}

async function mountView(path = '/apps') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/apps', name: 'app-management', component: AppManagementView }],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(AppManagementView, { global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

type Wrapper = Awaited<ReturnType<typeof mountView>>['wrapper']

/** 조회 영역의 드롭다운에서 값을 고릅니다. */
async function choose(wrapper: Wrapper, label: string, value: string) {
  const dropdown = wrapper
    .findAllComponents(XDropdown)
    .find((item) => item.find(`[aria-label="${label}"]`).exists())
  if (!dropdown) throw new Error(`${label} 드롭다운이 없습니다.`)
  dropdown.vm.$emit('update:modelValue', value)
  await flushPromises()
}

function lastQuery() {
  return vi.mocked(getAdminApps).mock.lastCall?.[0]
}

enableAutoUnmount(afterEach)

describe('AppManagementView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.stubEnv('VITE_PORTAL_URL', PORTAL)
    vi.mocked(getAdminApps).mockResolvedValue({
      items: [PENDING, CHECKING],
      page: 1,
      totalCount: 12,
    })
  })
  afterEach(() => vi.unstubAllEnvs())

  it('모든 앱을 단계 · 분류 배지, 도메인, 저장소, 담당 현업자, 최근 변경 시각과 함께 보여 준다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.find('h2').text()).toBe('앱 관리')
    expect(getAdminApps).toHaveBeenCalledWith({
      keyword: '',
      stage: null,
      category: null,
      sort: 'UPDATED',
      page: 1,
      size: 10,
    })
    expect(wrapper.text()).toContain('전체 앱 12개')
    const rows = wrapper.findAll('tbody tr')
    expect(rows.map((row) => row.findAll('td').map((cell) => cell.text()))).toEqual([
      [
        '판매량 대시보드',
        '승인 대기',
        '대시보드',
        'sales-dashboard',
        'gscode-apps/sales-dashboard (새 탭에서 열림)',
        '홍길동',
        '2026.10.20 14:05',
      ],
      // 확인용 배포를 마친 만드는 중 앱은 「확인용 배포 완료」, 저장소가 없으면 「연결 전」입니다.
      [
        '출장 신청',
        '확인용 배포 완료',
        '기타',
        'trip-form',
        '연결 전',
        '김현업',
        '2026.10.20 14:05',
      ],
    ])
    const repo = rows[0]?.get(`a[href="${PENDING.repoWebUrl}"]`)
    expect(repo?.attributes('target')).toBe('_blank')
    expect(repo?.attributes('rel')).toBe('noopener noreferrer')
    expect(wrapper.get('button[aria-label="1페이지"]').attributes('aria-current')).toBe('page')
    expect(wrapper.find('button[aria-label="2페이지"]').exists()).toBe(true)
  })

  it('앱 이름은 배포 포털의 앱 상세로 보내고, 포털 주소가 없으면 이름만 보여 준다', async () => {
    const { wrapper } = await mountView()
    expect(wrapper.get('tbody tr td a').attributes('href')).toBe(`${PORTAL}/apps/3`)
    wrapper.unmount()

    vi.stubEnv('VITE_PORTAL_URL', '')
    const { wrapper: local } = await mountView()
    expect(local.findAll('tbody tr')[1]?.find('a').exists()).toBe(false)
    expect(local.get('tbody tr td').text()).toBe('판매량 대시보드')
  })

  it('검색 · 단계 · 분류 · 정렬은 검색을 누르면 주소 쿼리에 두고 첫 페이지부터 다시 부른다', async () => {
    const { wrapper, router } = await mountView('/apps?page=2')
    expect(lastQuery()).toMatchObject({ page: 2 })

    await choose(wrapper, '단계', 'OPERATING')
    await choose(wrapper, '분류', 'DASHBOARD')
    await choose(wrapper, '정렬', 'NAME')
    await wrapper.get('input[aria-label="앱 검색"]').setValue('  판매  ')
    // 고르기만 해서는 다시 부르지 않습니다.
    expect(getAdminApps).toHaveBeenCalledTimes(1)
    await wrapper.get('form[role="search"]').trigger('submit')
    await flushPromises()
    expect(lastQuery()).toMatchObject({
      keyword: '판매',
      stage: 'OPERATING',
      category: 'DASHBOARD',
      sort: 'NAME',
      page: 1,
    })
    expect(router.currentRoute.value.query).toEqual({
      stage: 'OPERATING',
      category: 'DASHBOARD',
      sort: 'NAME',
      keyword: '판매',
    })
    expect(wrapper.text()).toContain('검색 결과 12개')

    // 초기화 버튼은 조건을 풀고 바로 다시 부르며, 정렬은 남깁니다.
    await wrapper.get('form[role="search"] button[aria-label="초기화"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ sort: 'NAME' })
    expect(lastQuery()).toMatchObject({ keyword: '', stage: null, category: null, sort: 'NAME' })
    expect(wrapper.get<HTMLInputElement>('input[aria-label="앱 검색"]').element.value).toBe('')
  })

  it('조건이 그대로여도 검색을 누르면 목록을 다시 부른다', async () => {
    const { wrapper } = await mountView()
    expect(getAdminApps).toHaveBeenCalledTimes(1)

    await wrapper.get('form[role="search"]').trigger('submit')
    await flushPromises()

    expect(getAdminApps).toHaveBeenCalledTimes(2)
  })

  it('쪽 번호로 페이지를 넘긴다', async () => {
    const { wrapper } = await mountView()

    await wrapper.get('button[aria-label="2페이지"]').trigger('click')
    await flushPromises()
    expect(lastQuery()).toMatchObject({ page: 2 })
    expect(wrapper.get('button[aria-label="2페이지"]').attributes('aria-current')).toBe('page')
  })

  it('조건에 맞는 앱이 없으면 안내를 보여 준다', async () => {
    vi.mocked(getAdminApps).mockResolvedValue({ items: [], page: 1, totalCount: 0 })
    const { wrapper } = await mountView('/apps?keyword=없는앱')

    expect(wrapper.text()).toContain('조건에 맞는 앱이 없습니다')
  })

  it('불러오지 못하면 상태 코드에 맞는 안내를 보여 준다', async () => {
    vi.mocked(getAdminApps).mockRejectedValue(new ApiError(403, 'ERR-COMMON-03', '권한 없음'))
    const { wrapper } = await mountView()

    expect(wrapper.get('[role="alert"]').text()).toBe('권한이 없습니다.')
    expect(wrapper.findAll('tbody tr')).toHaveLength(0)
  })
})
