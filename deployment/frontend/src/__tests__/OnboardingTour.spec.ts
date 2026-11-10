import { afterEach, describe, expect, it } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import OnboardingTour from '@/components/onboarding/OnboardingTour.vue'
import { readOnboardingStatus } from '@/lib/onboarding'

let wrapper: VueWrapper | undefined
let router: Router

async function show(path = '/apps') {
  document.body.innerHTML =
    '<div class="app-shell"><button id="app-gnb-help">시작 안내</button><main class="app-main"><h1>현재 화면</h1></main></div>'
  document.getElementById('app-gnb-help')!.focus()
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/apps', name: 'app-store', component: { template: '<div />' } },
      { path: '/dashboard', name: 'dashboard', component: { template: '<div />' } },
      { path: '/inquiries', name: 'inquiry-list', component: { template: '<div />' } },
      {
        path: '/settings/ai-connections',
        name: 'ai-connections',
        component: { template: '<div />' },
      },
      { path: '/approvals', name: 'approval-list', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  await router.isReady()
  wrapper = mount(OnboardingTour, {
    props: {
      memberId: '11',
      open: true,
      'onUpdate:open': (value) => {
        void wrapper?.setProps({ open: value })
      },
    },
    attachTo: document.body,
    global: { plugins: [router] },
  })
  await flushPromises()
  return new DOMWrapper(document.body)
}

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  localStorage.clear()
  document.body.innerHTML = ''
})

describe('현재 페이지의 시작 안내', () => {
  it.each([
    { path: '/apps?sort=LATEST#list', title: '필요한 앱을 먼저 찾아보세요', count: 3 },
    { path: '/dashboard?stage=DEVELOPING#apps', title: '내 앱은 여기서 관리해요', count: 3 },
    { path: '/inquiries?mine=true#list', title: '해결하기 어려운 문제를 문의하세요', count: 3 },
    { path: '/settings/ai-connections', title: 'AI 도구 연결을 확인해요', count: 2 },
    { path: '/approvals?tab=pending', title: '공개 요청을 검토해요', count: 2 },
  ])(
    '$path의 안내만 끝까지 보여 주고 주소 · 검색 조건을 유지한다',
    async ({ path, title, count }) => {
      const view = await show(path)
      expect(view.get('[role="dialog"]').text()).toContain(title)
      expect(view.text()).toContain(`1 / ${count}`)
      expect(
        view
          .findAll('button')
          .find((button) => button.text() === '이전')!
          .attributes('disabled'),
      ).toBeDefined()
      for (let index = 1; index < count; index += 1) {
        await view.get('[data-tour-next]').trigger('click')
        await flushPromises()
        expect(router.currentRoute.value.fullPath).toBe(path)
      }
      expect(view.get('[data-tour-next]').text()).toBe('확인')
      await view.get('[data-tour-next]').trigger('click')
      await flushPromises()
      expect(readOnboardingStatus('11')).toBe('completed')
      expect(readOnboardingStatus('11', String(router.currentRoute.value.name))).toBe('completed')
      expect(router.currentRoute.value.fullPath).toBe(path)
      expect(view.find('[role="dialog"]').exists()).toBe(false)
      expect(document.querySelector('.app-shell')!.hasAttribute('inert')).toBe(false)
      expect(document.activeElement?.id).toBe('app-gnb-help')
    },
  )

  it('이전 버튼도 현재 페이지 안의 설명만 바꾼다', async () => {
    const view = await show('/dashboard')
    await view.get('[data-tour-next]').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('아이디어를 AI와 함께 앱으로')
    await view
      .findAll('button')
      .find((button) => button.text() === '이전')!
      .trigger('click')
    await flushPromises()
    expect(view.text()).toContain('내 앱은 여기서 관리해요')
    expect(router.currentRoute.value.fullPath).toBe('/dashboard')
  })

  it('건너뛴 뒤 다른 탭에서 다시 열면 그 탭의 첫 설명을 보여 준다', async () => {
    const view = await show('/apps')
    await view.get('[role="dialog"]').trigger('keydown', { key: 'Escape' })
    await flushPromises()
    expect(readOnboardingStatus('11')).toBe('skipped')
    await router.push('/inquiries?mine=true')
    await wrapper!.setProps({ open: true })
    await flushPromises()
    expect(view.get('[role="dialog"]').text()).toContain('해결하기 어려운 문제를 문의하세요')
    expect(view.text()).toContain('1 / 3')
    expect(router.currentRoute.value.fullPath).toBe('/inquiries?mine=true')
  })

  it('사용자가 다른 페이지로 이동하면 안내를 닫고 배경 조작을 돌려준다', async () => {
    const view = await show('/dashboard')
    await view.get('[data-tour-next]').trigger('click')
    await flushPromises()
    await router.push('/settings/ai-connections')
    await flushPromises()
    expect(view.find('[role="dialog"]').exists()).toBe(false)
    expect(document.querySelector('.app-shell')!.hasAttribute('inert')).toBe(false)
    expect(router.currentRoute.value.name).toBe('ai-connections')
    expect(readOnboardingStatus('11', 'dashboard')).toBe('skipped')
    expect(readOnboardingStatus('11', 'ai-connections')).toBeNull()
  })
})
