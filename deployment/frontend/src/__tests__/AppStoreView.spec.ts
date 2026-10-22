// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ProjectSummary } from '../api/project'
import router from '../router'
import AppStoreView from '../views/AppStoreView.vue'

const APP: ProjectSummary = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  category: 'DASHBOARD',
  description: '지역별 판매량을 봅니다.',
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  createdAt: '2026-10-01T10:00:00+09:00',
  updatedAt: '2026-10-01T10:00:00+09:00',
}

function pageResponse(data: ProjectSummary[], totalCount = data.length, page = 1): Response {
  return new Response(JSON.stringify({ data, page, totalCount }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function mountView(fetchMock: ReturnType<typeof vi.fn<typeof fetch>>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AppStoreView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

function calledUrls(fetchMock: ReturnType<typeof vi.fn<typeof fetch>>): string[] {
  return fetchMock.mock.calls.map(([input]) => String(input))
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('AppStoreView', () => {
  it('운영 중인 앱을 이름순으로 불러와 카드로 보여 준다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => pageResponse([APP]))
    const wrapper = await mountView(fetchMock)

    expect(calledUrls(fetchMock)).toEqual([
      '/api/v1/projects?status=OPERATING&sort=NAME&page=1&size=24',
    ])
    const card = wrapper.find('a[href="/apps/3"]')
    expect(card.text()).toContain('판매량 대시보드')
    expect(card.text()).toContain('대시보드')
    expect(card.text()).toContain('지역별 판매량을 봅니다.')
    expect(card.text()).toContain('홍길동')
    expect(wrapper.text()).toContain('앱 1개')
  })

  it('검색어·분류·정렬을 바꾸면 그 조건으로 다시 불러온다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => pageResponse([APP]))
    const wrapper = await mountView(fetchMock)

    await wrapper.find('input[type=search]').setValue(' 판매 ')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '기타')!
      .trigger('click')
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '최신순')!
      .trigger('click')
    await flushPromises()

    expect(calledUrls(fetchMock).slice(1)).toEqual([
      `/api/v1/projects?keyword=${encodeURIComponent('판매')}&status=OPERATING&sort=NAME&page=1&size=24`,
      `/api/v1/projects?keyword=${encodeURIComponent('판매')}&category=ETC&status=OPERATING&sort=NAME&page=1&size=24`,
      `/api/v1/projects?keyword=${encodeURIComponent('판매')}&category=ETC&status=OPERATING&sort=LATEST&page=1&size=24`,
    ])
  })

  it('남은 앱이 있으면 더 보기로 다음 쪽을 이어 붙인다', async () => {
    const second = { ...APP, projectId: 4, name: '출장 신청' }
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(pageResponse([APP], 2))
      .mockResolvedValueOnce(pageResponse([second], 2, 2))
    const wrapper = await mountView(fetchMock)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '더 보기')!
      .trigger('click')
    await flushPromises()

    expect(calledUrls(fetchMock)[1]).toContain('page=2')
    expect(wrapper.findAll('ul > li')).toHaveLength(2)
    expect(wrapper.findAll('button').some((b) => b.text() === '더 보기')).toBe(false)
  })

  it('공개된 앱이 없으면 알린다', async () => {
    const wrapper = await mountView(vi.fn<typeof fetch>(async () => pageResponse([])))

    expect(wrapper.text()).toContain('아직 공개된 앱이 없습니다.')
  })
})
