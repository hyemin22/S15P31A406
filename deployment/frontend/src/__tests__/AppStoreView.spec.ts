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
  lastPublishedAt: '2026-10-20T15:30:00+09:00',
  thumbnailUrl: null,
  favorite: false,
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
  it('카드와 「상세」 창 위쪽에 썸네일을, 없으면 기본 그림을 보여 준다', async () => {
    URL.createObjectURL = () => 'blob:thumb'
    const withThumbnail = {
      ...APP,
      thumbnailUrl: '/api/v1/projects/3/thumbnail?v=manual-1',
    }
    const other = { ...APP, projectId: 4, name: '재고 현황' }
    const fetchMock = vi.fn<typeof fetch>(async (input) =>
      String(input).includes('/thumbnail')
        ? new Response(new Blob([new Uint8Array([1])], { type: 'image/png' }), { status: 200 })
        : pageResponse([withThumbnail, other]),
    )
    const wrapper = await mountView(fetchMock)

    const cards = wrapper.findAll('ul > li .x-card')
    expect(cards[0]!.find('[data-testid=app-thumbnail] img').attributes('src')).toBe('blob:thumb')
    expect(cards[1]!.find('[data-testid=app-thumbnail-placeholder]').exists()).toBe(true)
    expect(calledUrls(fetchMock)).toContain('/api/v1/projects/3/thumbnail?v=manual-1')

    await cards[0]!
      .findAll('button')
      .find((b) => b.text().startsWith('상세'))!
      .trigger('click')
    await flushPromises()
    expect(
      document.body
        .querySelector('[role="dialog"] [data-testid=app-thumbnail] img')
        ?.getAttribute('src'),
    ).toBe('blob:thumb')
  })

  it('운영 중인 앱을 이름순으로 불러와 제작자 없이 카드로 보여 준다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => pageResponse([APP]))
    const wrapper = await mountView(fetchMock)

    expect(calledUrls(fetchMock)).toEqual([
      '/api/v1/projects?status=OPERATING&sort=NAME&page=1&size=24',
    ])
    const card = wrapper.find('ul > li .x-card')
    expect(card.text()).toContain('판매량 대시보드')
    expect(card.text()).toContain('대시보드')
    expect(card.text()).toContain('지역별 판매량을 봅니다.')
    expect(card.text()).not.toContain('홍길동')
    expect(wrapper.text()).toContain('앱 1개')
  })

  it('카드를 눌러도 아무 화면으로도 옮기지 않는다', async () => {
    const push = vi.spyOn(router, 'push')
    const wrapper = await mountView(vi.fn<typeof fetch>(async () => pageResponse([APP])))

    expect(wrapper.find('a[href="/apps/3"]').exists()).toBe(false)
    await wrapper.find('ul > li .x-card').trigger('click')
    await flushPromises()

    expect(push).not.toHaveBeenCalled()
    expect(document.body.querySelector('[role="dialog"]')).toBeNull()
    push.mockRestore()
  })

  it('열기는 앱을 포털 본문에서 연다', async () => {
    const wrapper = await mountView(vi.fn<typeof fetch>(async () => pageResponse([APP])))

    const open = wrapper.findAll('ul > li a').find((a) => a.text().startsWith('열기'))!
    expect(open.attributes('href')).toBe('/apps/3/view?environment=live')
    expect(open.attributes('target')).toBeUndefined()
  })

  it('상세는 이름·설명 전문·제작자·마지막 업데이트 일자를 창으로 보여 준다', async () => {
    const app = { ...APP, description: '지역별 판매량을 봅니다.\n매일 아침 갱신합니다.' }
    const wrapper = await mountView(vi.fn<typeof fetch>(async () => pageResponse([app])))

    await wrapper
      .findAll('ul > li button')
      .find((b) => b.text().startsWith('상세'))!
      .trigger('click')
    await flushPromises()

    const dialog = document.body.querySelector('[role="dialog"]')!
    expect(dialog.querySelector('h2')!.textContent).toBe('판매량 대시보드')
    expect(dialog.textContent).toContain('지역별 판매량을 봅니다.\n매일 아침 갱신합니다.')
    expect(dialog.textContent).toContain('홍길동')
    expect(dialog.textContent).toContain('마지막 업데이트 일자')
    expect(dialog.textContent).toContain('2026.10.20')
  })

  it('공개 기록이 없는 앱은 상세에 기록 없음으로 보여 준다', async () => {
    const app = { ...APP, description: null, lastPublishedAt: null }
    const wrapper = await mountView(vi.fn<typeof fetch>(async () => pageResponse([app])))

    await wrapper
      .findAll('ul > li button')
      .find((b) => b.text().startsWith('상세'))!
      .trigger('click')
    await flushPromises()

    const dialog = document.body.querySelector('[role="dialog"]')!
    expect(dialog.textContent).toContain('설명이 없습니다.')
    expect(dialog.textContent).toContain('기록 없음')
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

  it('처음에는 카드 스켈레톤을, 조건을 바꿔 다시 읽는 동안에는 지난 카드를 흐리게 남긴다', async () => {
    const pending: ((response: Response) => void)[] = []
    const fetchMock = vi.fn<typeof fetch>(
      () => new Promise<Response>((resolve) => pending.push(resolve)),
    )
    const wrapper = await mountView(fetchMock)

    expect(wrapper.get('[data-loading] [role="status"]').text()).toBe('앱 목록을 불러오는 중')
    expect(wrapper.find('[data-loading]').attributes('aria-busy')).toBe('true')
    expect(wrapper.findAll('.app-store__card')).toHaveLength(0)

    pending.shift()!(pageResponse([APP]))
    await flushPromises()
    expect(wrapper.find('[data-loading]').exists()).toBe(false)
    expect(wrapper.findAll('.app-store__card')).toHaveLength(1)

    const latest = wrapper.findAll('[aria-label="정렬"] button').find((b) => b.text() === '최신순')
    await latest!.trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-loading]').exists()).toBe(false)
    expect(wrapper.findAll('.app-store__card')).toHaveLength(1)
    expect(wrapper.get('[aria-busy="true"]').classes()).toContain('app-store__results--loading')

    pending.shift()!(pageResponse([APP]))
    await flushPromises()
    expect(wrapper.find('[aria-busy="true"]').exists()).toBe(false)
  })
})
