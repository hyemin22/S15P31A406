import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ApiError } from '@/api/http'
import { listAdminProjects, type AdminProject } from '@/api/project'
import router from '@/router'
import AdminAppsView from '@/views/AdminAppsView.vue'

vi.mock('@/api/project', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/project')>()),
  listAdminProjects: vi.fn<typeof listAdminProjects>(),
}))

const PENDING: AdminProject = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  category: 'DASHBOARD',
  status: 'OPERATING',
  stage: 'PENDING_REVIEW',
  devDeployed: true,
  owner: { memberId: 11, name: '홍길동' },
  repoUrl: 'gscode-apps/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode-apps/sales-dashboard',
  createdAt: '2026-10-01T09:00:00+09:00',
  updatedAt: '2026-10-20T14:05:00+09:00',
}
const CHECKING: AdminProject = {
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

let wrapper: VueWrapper
beforeEach(() => {
  vi.mocked(listAdminProjects)
    .mockReset()
    .mockResolvedValue({ data: [PENDING, CHECKING], page: 1, totalCount: 12 })
})
afterEach(() => wrapper?.unmount())

async function render() {
  wrapper = mount(AdminAppsView, { global: { plugins: [router] } })
  await flushPromises()
}

function group(label: string) {
  return wrapper.get(`[aria-label="${label}"]`)
}

async function press(label: string, button: string) {
  await group(label)
    .findAll('button')
    .find((b) => b.text() === button)!
    .trigger('click')
  await flushPromises()
}

describe('앱 관리', () => {
  it('모든 앱을 단계 · 분류 배지, 도메인, 저장소, 담당 현업자, 최근 변경 시각과 함께 보여 준다', async () => {
    await render()

    expect(listAdminProjects).toHaveBeenCalledWith({
      keyword: '',
      stage: undefined,
      category: undefined,
      sort: 'UPDATED',
      page: 1,
      size: 10,
    })
    expect(wrapper.text()).toContain('전체 앱 12개')
    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    const cells = rows[0]!.findAll('td').map((cell) => cell.text())
    expect(cells).toEqual([
      '판매량 대시보드',
      '승인 대기',
      '대시보드',
      'sales-dashboard',
      'gscode-apps/sales-dashboard(새 탭에서 열림)',
      '홍길동',
      '2026.10.20 14:05',
    ])
    // 확인용 배포를 마친 만드는 중 앱은 대시보드처럼 「확인용 배포 완료」로 보여 줍니다.
    expect(rows[1]!.findAll('td')[1]!.text()).toBe('확인용 배포 완료')
    // 저장소는 새 탭 링크로 열고, 연결 전이면 글자로 알립니다.
    const repo = rows[0]!.get('a[href="https://gitlab.example.com/gscode-apps/sales-dashboard"]')
    expect(repo.attributes('target')).toBe('_blank')
    expect(repo.attributes('rel')).toBe('noopener noreferrer')
    expect(rows[1]!.findAll('td')[4]!.text()).toBe('연결 전')
    expect(rows[0]!.get('a').attributes('href')).toBe('/apps/3')
    expect(wrapper.text()).toContain('1 / 2')
  })

  it('확인용 배포를 마치고 공개 심사 중인 만드는 중 앱은 승인 대기로 보여 준다', async () => {
    vi.mocked(listAdminProjects).mockResolvedValue({
      data: [{ ...CHECKING, stage: 'PENDING_REVIEW', devDeployed: true }],
      page: 1,
      totalCount: 1,
    })
    await render()

    const badge = wrapper.get('tbody tr').findAll('td')[1]!
    expect(badge.text()).toBe('승인 대기')
    expect(badge.get('[data-slot=badge]').classes()).toContain('bg-warning-soft')
  })

  it('검색 · 단계 · 분류 · 정렬은 첫 페이지부터 다시 부르고, 페이지를 넘길 수 있다', async () => {
    await render()

    await wrapper.get('[aria-label="다음 페이지"]').trigger('click')
    await flushPromises()
    expect(listAdminProjects).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }))

    await wrapper.get('input[type=search]').setValue(' 홍길동 ')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(listAdminProjects).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: '홍길동', page: 1 }),
    )

    await press('단계 필터', '승인 대기')
    await press('분류 필터', '기타')
    await press('정렬', '이름순')
    expect(listAdminProjects).toHaveBeenLastCalledWith({
      keyword: '홍길동',
      stage: 'PENDING_REVIEW',
      category: 'ETC',
      sort: 'NAME',
      page: 1,
      size: 10,
    })
    expect(wrapper.text()).toContain('검색 결과')

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '필터 초기화')!
      .trigger('click')
    await flushPromises()
    expect(listAdminProjects).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: '', stage: undefined, category: undefined, page: 1 }),
    )
    expect((wrapper.get('input[type=search]').element as HTMLInputElement).value).toBe('')
  })

  it('조건에 맞는 앱이 없으면 안내하고, 불러오지 못하면 이유와 다시 불러오기를 보여 준다', async () => {
    vi.mocked(listAdminProjects).mockResolvedValueOnce({ data: [], page: 1, totalCount: 0 })
    await render()
    expect(wrapper.text()).toContain('아직 등록된 앱이 없습니다')
    wrapper.unmount()

    vi.mocked(listAdminProjects).mockRejectedValueOnce(
      new ApiError(403, 'ERR-COMMON-03', '권한이 없습니다.'),
    )
    await render()
    expect(wrapper.get('[role="alert"]').text()).toContain('권한이 없습니다.')
    expect(wrapper.find('tbody').exists()).toBe(false)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '다시 불러오기')!
      .trigger('click')
    await flushPromises()
    expect(wrapper.findAll('tbody tr')).toHaveLength(2)
  })
})
