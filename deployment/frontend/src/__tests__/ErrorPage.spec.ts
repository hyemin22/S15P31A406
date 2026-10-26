import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ErrorPage from '@/errors/ErrorPage.vue'
import { errorPages, errorStatus, gatewayNotFoundPage } from '@/errors/error-pages'
import { checkAccess } from '@/auth/guard'
import { createSession } from '@/auth/session'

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

  it('에러 페이지에서는 인증 갱신이나 API를 요청하지 않는다', async () => {
    const session = { ensure: vi.fn<() => Promise<void>>() } as unknown as ReturnType<
      typeof createSession
    >
    expect(await checkAccess(session, { name: 'error', meta: { publicError: true } })).toBe(true)
    expect(session.ensure).not.toHaveBeenCalled()
  })

  it('실제 403·404 경로를 인증 없이 열 수 있다', async () => {
    const router = (await import('@/router')).default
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
