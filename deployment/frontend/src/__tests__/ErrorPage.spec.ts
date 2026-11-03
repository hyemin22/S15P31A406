import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ErrorPage from '@/errors/ErrorPage.vue'
import { errorPages, errorStatus, gatewayNotFoundPage } from '@/errors/error-pages'
import { checkAccess } from '@/auth/guard'
import { createSession } from '@/auth/session'
import { getSession } from '@/auth/runtime'
// 라우터는 모든 화면을 불러오므로 테스트 안에서 처음 import하면 전체 실행 중 제한 시간(5초)을 넘길 수 있습니다.
import router from '@/router'

afterEach(() => vi.restoreAllMocks())

describe('공통 에러 페이지', () => {
  it.each(Object.keys(errorPages).map(Number))('%i 상태를 같은 화면 구조로 보여준다', (status) => {
    const wrapper = mount(ErrorPage, {
      props: { status, homeUrl: 'https://platform.example.invalid/' },
    })
    expect(wrapper.get('h1').text()).toBe(errorPages[errorStatus(status)].title)
    expect(wrapper.get('.error-numeral').text()).toBe(String(status))
    expect(wrapper.get('.error-home-button').attributes('href')).toBe(
      'https://platform.example.invalid/',
    )
    expect(wrapper.get('main').attributes('aria-labelledby')).toBe('error-title')
    wrapper.unmount()
  })

  it('Gateway 404 화면은 플랫폼 소개와 뒤로 가기·플랫폼 홈 링크를 보여준다', () => {
    const wrapper = mount(ErrorPage, {
      props: { gateway: true, homeUrl: 'https://platform.example.invalid/' },
    })
    expect(wrapper.get('h1').text()).toBe(gatewayNotFoundPage.title)
    expect(wrapper.get('.error-intro').text()).toBe(gatewayNotFoundPage.intro)
    expect(wrapper.get('.error-numeral').text()).toBe('404')
    const back = wrapper.get('[data-gscode-back]')
    expect(back.text()).toContain('이전 페이지로')
    expect(back.attributes('href')).toBe('https://platform.example.invalid/')
    expect(wrapper.get('.error-home-button').attributes('href')).toBe(
      'https://platform.example.invalid/',
    )
    wrapper.unmount()
  })

  it('일반 오류 화면에는 Gateway 전용 소개와 뒤로 가기가 없다', () => {
    const wrapper = mount(ErrorPage, { props: { status: 404 } })
    expect(wrapper.find('.error-intro').exists()).toBe(false)
    expect(wrapper.find('[data-gscode-back]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('알 수 없는 코드는 일반 오류로 안내한다', () => {
    expect(errorStatus(999)).toBe(500)
    expect(errorStatus('<script>')).toBe(500)
  })

  it('오류 화면도 로그인하지 않았으면 로그인 화면으로 보낸다', async () => {
    const session = createSession('https://localhost:8082')
    session.initialized.value = true
    const target = { name: 'error', meta: { requiresAuth: true, errorPage: true } }
    expect(await checkAccess(session, target)).toMatchObject({ name: 'auth' })
    session.info.value = {
      employeeNo: null,
      department: null,
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['DEVELOPER'],
      expiresAt: Date.now() + 900000,
    }
    const ensure = vi.spyOn(globalThis, 'fetch')
    expect(await checkAccess(session, target)).toBe(true)
    expect(ensure).not.toHaveBeenCalled()
    session.dispose()
  })

  it('실제 403·404 경로는 로그인 전에는 로그인 화면, 로그인 뒤에는 오류 화면을 연다', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 401 }))
    for (const path of ['/errors/403', '/this-page-does-not-exist']) {
      await router.push(path)
      await router.isReady()
      expect(router.currentRoute.value.name).toBe('auth')
    }
    const session = getSession()
    session.info.value = {
      employeeNo: null,
      department: null,
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['DEVELOPER'],
      expiresAt: Date.now() + 900000,
    }
    session.initialized.value = true
    const api = vi
      .spyOn(globalThis, 'fetch')
      .mockRejectedValue(new Error('오류 화면은 API 없이 표시해야 합니다.'))
    for (const path of ['/errors/403', '/this-page-does-not-exist']) {
      await router.push(path)
      await router.isReady()
      const matched = router.currentRoute.value.matched
      const component = matched[matched.length - 1]?.components?.default
      expect(component).toBeDefined()
      if (!component) throw new Error('오류 화면 라우트가 없습니다.')
      const wrapper = mount(component, {
        props: { status: path === '/errors/403' ? 403 : 404 },
        global: { plugins: [router] },
      })
      await flushPromises()
      expect(wrapper.get('.error-numeral').text()).toBe(path === '/errors/403' ? '403' : '404')
      wrapper.unmount()
    }
    expect(api).not.toHaveBeenCalled()
  })
})
