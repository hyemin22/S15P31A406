vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = {
    info: ref({
      memberId: '11',
      name: '테스트 사용자',
      email: 'tester@example.invalid',
      expiresAt: Date.now() + 900000,
      roles: ['DEVELOPER'],
    }),
  }
  return { getSession: () => session }
})
vi.mock('@/api/favorite', () => ({
  listFavorites: vi.fn<typeof import('@/api/favorite').listFavorites>(),
  addFavorite: vi.fn<typeof import('@/api/favorite').addFavorite>(),
  removeFavorite: vi.fn<typeof import('@/api/favorite').removeFavorite>(),
}))

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { getSession } from '@/auth/runtime'
import { listFavorites, type FavoriteProject } from '@/api/favorite'
import { useFavorites } from '@/lib/favorites'
import { useRecentApps } from '@/lib/recentApps'
import AppNavigation from '@/components/layout/AppNavigation.vue'

function favorite(projectId: number, name = `앱 ${projectId}`): FavoriteProject {
  return {
    projectId,
    name,
    domain: `app-${projectId}`,
    category: 'DASHBOARD',
    serviceUrl: `https://app-${projectId}.gscode.co.kr`,
    viewCount: 10 - projectId,
    favoritedAt: '2026-10-27T10:00:00+09:00',
  }
}
const SEVEN = Array.from({ length: 7 }, (_, index) => favorite(index + 1))

const wrappers: VueWrapper[] = []
beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  // 모듈에 하나뿐인 즐겨찾기 상태를 테스트마다 비웁니다(다른 사람으로 바꾸면 비움).
  useFavorites().setFavoriteOwner('reset')
  useFavorites().setFavoriteOwner(null)
  getSession().info.value!.memberId = '11'
  // 사이드바는 5개, 「전체 보기」 창은 검색어와 쪽에 맞춰 돌려줍니다.
  vi.mocked(listFavorites).mockImplementation(async (query = {}) => {
    const keyword = query.keyword?.trim() ?? ''
    const matched = SEVEN.filter((app) => app.name.includes(keyword))
    const size = query.size ?? 20
    const page = query.page ?? 1
    return {
      data: matched.slice((page - 1) * size, page * size),
      page,
      totalCount: matched.length,
    }
  })
})
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  vi.useRealTimers()
  document.body.innerHTML = ''
})

async function mountNavigation(path = '/') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/apps/:projectId/view', name: 'app-viewer', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  const wrapper = mount(
    {
      components: { AppNavigation },
      template: '<nav aria-label="주 메뉴"><AppNavigation /></nav>',
    },
    { attachTo: document.body, global: { plugins: [router] } },
  )
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}

function favoritesSection(wrapper: VueWrapper) {
  return wrapper.get('section[aria-labelledby="nav-favorites-title"]')
}

describe('사이드바 즐겨찾기 · 최근 방문', () => {
  it('즐겨찾기는 조회수 순 5개만 펼치고, 넘으면 전체 보기 창에서 검색한다', async () => {
    const { wrapper } = await mountNavigation()
    expect(listFavorites).toHaveBeenCalledWith({ page: 1, size: 5 })
    const section = favoritesSection(wrapper)
    expect(section.findAll('a').map((a) => a.text())).toEqual([
      '앱 1',
      '앱 2',
      '앱 3',
      '앱 4',
      '앱 5',
    ])
    expect(section.get('a').attributes('href')).toBe('/apps/1/view?environment=live')

    await section
      .findAll('button')
      .find((b) => b.text().startsWith('전체 보기'))!
      .trigger('click')
    await flushPromises()
    const dialog = document.querySelector<HTMLElement>('[role="dialog"]')!
    expect(dialog.textContent).toContain('앱 7')
    expect(dialog.querySelectorAll('li')).toHaveLength(7)

    vi.useFakeTimers()
    const input = dialog.querySelector<HTMLInputElement>('input[aria-label="즐겨찾기 검색"]')!
    input.value = '6'
    input.dispatchEvent(new Event('input'))
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(listFavorites).toHaveBeenLastCalledWith({ keyword: '6', page: 1, size: 20 })
    expect([...dialog.querySelectorAll('li')].map((li) => li.textContent?.trim())).toEqual([
      '앱 6조회 4',
    ])

    input.value = '없는 앱'
    input.dispatchEvent(new Event('input'))
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(dialog.textContent).toContain('찾는 앱이 없습니다.')
  })

  it('5개 이하면 전체 보기를 두지 않고, 없으면 앱 스토어에서 더하라고 안내한다', async () => {
    vi.mocked(listFavorites).mockResolvedValueOnce({ data: [favorite(1)], page: 1, totalCount: 1 })
    const first = await mountNavigation()
    expect(favoritesSection(first.wrapper).text()).not.toContain('전체 보기')
    first.wrapper.unmount()

    // 모듈에 하나뿐인 즐겨찾기 상태를 테스트마다 비웁니다(다른 사람으로 바꾸면 비움).

    useFavorites().setFavoriteOwner('reset')

    useFavorites().setFavoriteOwner(null)
    vi.mocked(listFavorites).mockResolvedValueOnce({ data: [], page: 1, totalCount: 0 })
    const { wrapper } = await mountNavigation()
    expect(favoritesSection(wrapper).text()).toContain('앱 스토어에서 별표를 눌러 더해 보세요.')
    expect(wrapper.get('section[aria-labelledby="nav-recent-title"]').text()).toContain(
      '최근에 연 앱이 없습니다.',
    )
  })

  it('최근 방문은 이 계정의 브라우저 기록을 보여 주고 지금 연 앱을 표시한다', async () => {
    const { recordVisit } = useRecentApps()
    recordVisit('22', { projectId: 9, name: '다른 계정 앱', environment: 'live' })
    recordVisit('11', { projectId: 3, name: '확인용 앱', environment: 'preview' })
    recordVisit('11', { projectId: 2, name: '운영 앱', environment: 'live' })
    const { wrapper } = await mountNavigation('/apps/3/view?environment=preview')
    const recent = wrapper.get('section[aria-labelledby="nav-recent-title"]')
    expect(recent.findAll('a').map((a) => a.text())).toEqual(['운영 앱', '확인용 앱확인용'])
    expect(recent.get('a[aria-current="page"]').attributes('href')).toBe(
      '/apps/3/view?environment=preview',
    )
    // 앱 항목은 LNB 하위 항목 모양(아이콘 + 이름)이고 지금 연 앱만 현재 위치로 강조합니다.
    const [other, currentLink] = recent.findAll('a')
    expect(other!.classes()).toContain('lnb-sub-item')
    expect(other!.classes()).not.toContain('lnb-sub-item--active')
    expect(other!.find('.x-icon').exists()).toBe(true)
    expect(currentLink!.classes()).toEqual(
      expect.arrayContaining(['lnb-sub-item', 'lnb-sub-item--active']),
    )
    expect(currentLink!.get('.x-badge').text()).toBe('확인용')
  })

  it('좁은 화면에서는 즐겨찾기 · 최근 방문을 아이콘 메뉴 항목 두 개로 두고 서브 메뉴로 연다', async () => {
    useRecentApps().recordVisit('11', { projectId: 2, name: '운영 앱', environment: 'live' })
    const { wrapper } = await mountNavigation()
    // 펼친 구역은 md 이상에서만 보이고, 서브 메뉴 버튼은 md 미만에서만 보입니다.
    // (md 기준 표시 · 숨김은 scoped CSS의 미디어 쿼리가 맡습니다.)
    expect(favoritesSection(wrapper).classes()).toContain('lnb-section')
    const triggers = wrapper.findAll('button[aria-haspopup="menu"]')
    expect(triggers.map((t) => t.text())).toEqual(['즐겨찾기', '최근 방문'])
    triggers.forEach((trigger) => {
      expect(trigger.classes()).toContain('lnb-menu-trigger')
      expect(trigger.attributes('aria-expanded')).toBe('false')
      // 아이콘만 보이고, 이름은 화면 읽기 프로그램과 팝오버로 알려 줍니다(브라우저 기본 툴팁은 두지 않음).
      expect(trigger.find('.x-icon').exists()).toBe(true)
      expect(trigger.get('.sr-only').text()).toBe(trigger.text())
      expect(trigger.attributes('title')).toBeUndefined()
    })

    await triggers[0]!.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(triggers[0]!.attributes('aria-expanded')).toBe('true')
    const menu = document.querySelector<HTMLElement>('[role="menu"]')!
    const items = [...menu.querySelectorAll('[role="menuitem"]')].map((item) =>
      item.textContent?.trim(),
    )
    expect(items).toEqual(['앱 1', '앱 2', '앱 3', '앱 4', '앱 5', '전체 보기 즐겨찾기 7개'])
    expect(menu.querySelector('a[role="menuitem"]')!.getAttribute('href')).toBe(
      '/apps/1/view?environment=live',
    )

    menu.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(triggers[0]!.attributes('aria-expanded')).toBe('false')

    await triggers[1]!.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(document.querySelector('[role="menu"]')!.textContent).toContain('운영 앱')
  })

  // S15P31A406-497: 1280px 미만(아이콘 세로 메뉴 포함)은 아이콘 메뉴 항목에 이름 팝오버를 띄운다
  it('아이콘 메뉴 항목은 호버 · 포커스하면 이름 팝오버를 띄우고, 서브 메뉴가 열려 있으면 띄우지 않는다(세로 메뉴는 옆으로 펼침)', async () => {
    // 1024px: 1280px 미만이고 768px 이상(아이콘 세로 메뉴)
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query === '(max-width: 1279px)' || query === '(min-width: 768px)',
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    }))
    const { wrapper } = await mountNavigation()
    const holder = wrapper.get('#lnb-menu-favorites')
    const trigger = holder.get('button.lnb-menu-trigger')
    const popover = () => document.getElementById(holder.attributes('aria-describedby')!)!
    const recentHolder = wrapper.get('#lnb-menu-recent')

    expect(popover().textContent?.trim()).toBe('즐겨찾기')
    expect(popover().classList).toContain('x-tooltip-float--right')
    expect(
      document.getElementById(recentHolder.attributes('aria-describedby')!)!.textContent?.trim(),
    ).toBe('최근 방문')

    await holder.trigger('mouseenter')
    expect(popover().style.display).toBe('')
    await holder.trigger('mouseleave')
    expect(popover().style.display).toBe('none')
    await trigger.trigger('focusin')
    expect(popover().style.display).toBe('')
    await trigger.trigger('focusout')
    expect(popover().style.display).toBe('none')

    // 서브 메뉴를 열면 그 메뉴의 팝오버를 치웁니다.
    await trigger.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(trigger.attributes('aria-expanded')).toBe('true')
    // 아이콘 세로 메뉴에서는 서브 메뉴를 메뉴 옆(오른쪽)으로 펼칩니다.
    expect(document.querySelector('[role="menu"]')!.getAttribute('data-side')).toBe('right')
    expect(holder.attributes('aria-describedby')).toBeUndefined()
    expect(
      [...document.querySelectorAll('[role="tooltip"]')].map((el) => el.textContent?.trim()),
    ).toEqual(['최근 방문'])
    vi.unstubAllGlobals()
  })

  it('서브 메뉴의 전체 보기는 검색 창을 연다', async () => {
    const { wrapper } = await mountNavigation()
    await wrapper.findAll('button[aria-haspopup="menu"]')[0]!.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    const all = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((item) =>
      item.textContent?.includes('전체 보기'),
    )!
    all.click()
    await flushPromises()
    await new Promise((resolve) => setTimeout(resolve))
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain('앱 7')
  })

  it('다른 사람으로 다시 로그인하면 앞사람의 즐겨찾기와 최근 방문을 비운다', async () => {
    useRecentApps().recordVisit('11', { projectId: 2, name: '내 앱', environment: 'live' })
    const { wrapper } = await mountNavigation()
    expect(favoritesSection(wrapper).text()).toContain('앱 1')

    vi.mocked(listFavorites).mockResolvedValue({ data: [], page: 1, totalCount: 0 })
    getSession().info.value!.memberId = '22'
    await flushPromises()
    expect(favoritesSection(wrapper).text()).not.toContain('앱 1')
    expect(wrapper.get('section[aria-labelledby="nav-recent-title"]').text()).not.toContain('내 앱')
  })

  it('즐겨찾기를 받는 동안 짧은 스켈레톤 행을 보여 준다', async () => {
    let resolve!: (page: Awaited<ReturnType<typeof listFavorites>>) => void
    vi.mocked(listFavorites).mockImplementationOnce(() => new Promise((done) => (resolve = done)))
    const { wrapper } = await mountNavigation()

    const loading = favoritesSection(wrapper).get('[aria-busy="true"]')
    expect(loading.get('[role="status"]').text()).toBe('즐겨찾기를 불러오는 중')
    expect(loading.findAll('.x-skeleton').length).toBeGreaterThan(0)

    resolve({ data: [favorite(1)], page: 1, totalCount: 1 })
    await flushPromises()
    expect(favoritesSection(wrapper).find('[aria-busy="true"]').exists()).toBe(false)
    expect(favoritesSection(wrapper).text()).toContain(favorite(1).name)
  })
})
