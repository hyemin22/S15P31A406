import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { disposeSession } from '@/auth/runtime'
import AuthView from '../views/AuthView.vue'

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/login', component: AuthView },
    { path: '/dashboard', component: { template: '<div />' } },
    { path: '/apps', component: { template: '<div />' } },
  ],
})
beforeEach(disposeSession)
afterEach(() => {
  disposeSession()
  vi.unstubAllGlobals()
})

describe('App', () => {
  it('미인증 상태에서 시안의 회사 계정 로그인 버튼을 표시한다', async () => {
    vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: { request: (_name: string, action: () => Promise<void>) => action() },
    })
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 401 })),
    )
    const wrapper = mount(AuthView, { global: { plugins: [router] } })
    await flushPromises()
    expect(wrapper.text()).toContain('개발 · 배포 · 운영 플랫폼')
    expect(wrapper.get('header img[alt=""]').attributes('src')).toContain('gs-symbol')
    expect(wrapper.find('button').text()).toContain('회사 계정으로 로그인')
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    wrapper.unmount()
    vi.unstubAllEnvs()
  })

  it('로그인 정보를 표시하고 서버 로그아웃 성공 후 로그인 버튼으로 돌아간다', async () => {
    vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: { request: (_name: string, action: () => Promise<void>) => action() },
    })
    const payload = btoa(
      JSON.stringify({
        sub: '42',
        roles: ['DEVELOPER'],
        exp: Math.floor(Date.now() / 1000) + 900,
      }),
    )
    vi.stubGlobal(
      'fetch',
      vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(
          new Response(JSON.stringify({ data: { accessToken: `h.${payload}.s` } })),
        )
        .mockResolvedValueOnce(
          new Response(
            JSON.stringify({
              data: {
                memberId: 42,
                name: '테스트 사용자',
                email: 'test@example.invalid',
                role: 'DEVELOPER',
              },
            }),
          ),
        )
        .mockResolvedValueOnce(new Response(null, { status: 204 })),
    )
    const wrapper = mount(AuthView, { global: { plugins: [router] } })
    await flushPromises()
    expect(wrapper.text()).toContain('테스트 사용자')
    expect(wrapper.text()).toContain('test@example.invalid')
    expect(wrapper.text()).toContain('현업 개발자')
    expect(wrapper.text()).not.toContain(payload)
    await wrapper.find('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('안전하게 로그아웃했습니다.')
    expect(wrapper.find('button').text()).toContain('회사 계정으로 로그인')
    wrapper.unmount()
    vi.unstubAllEnvs()
  })
  describe('Entra 로그인 방식', () => {
    function stubLocks() {
      vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
      Object.defineProperty(navigator, 'locks', {
        configurable: true,
        value: { request: (_name: string, action: () => Promise<void>) => action() },
      })
    }
    afterEach(() => vi.unstubAllEnvs())

    it('켜진 회사·개발용 등록 정보마다 버튼을 두고 고른 방식과 앱 복귀 값을 인증 서버에 넘긴다', async () => {
      stubLocks()
      const fetchMock = vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(new Response(null, { status: 401 }))
        .mockResolvedValueOnce(new Response(JSON.stringify({ data: ['CORP', 'DEV', 'OTHER'] })))
      vi.stubGlobal('fetch', fetchMock)
      const assign = vi.fn<(url: string) => void>()
      vi.stubGlobal('location', { ...window.location, assign })
      const appState = 'a'.repeat(64)
      await router.push('/login?appState=' + appState)
      const wrapper = mount(AuthView, { global: { plugins: [router] } })
      await flushPromises()
      expect(String(fetchMock.mock.calls[1]?.[0])).toBe(
        'https://localhost:8082/api/v1/auth/sso/providers',
      )
      const buttons = wrapper.findAll('button')
      expect(buttons.map((button) => button.text())).toEqual([
        '회사 계정으로 로그인',
        '개발용 계정으로 로그인',
      ])
      await wrapper.get('[data-testid="login-DEV"]').trigger('click')
      expect(assign).toHaveBeenCalledWith(
        `https://localhost:8082/api/v1/auth/sso/login?provider=DEV&appState=${appState}`,
      )
      wrapper.unmount()
      await router.push('/login')
    })

    it('개발용을 끄면 회사 버튼만 보이고, 목록을 못 받으면 인증 서버가 고르는 기본 버튼을 둔다', async () => {
      stubLocks()
      const assign = vi.fn<(url: string) => void>()
      vi.stubGlobal('location', { ...window.location, assign })
      vi.stubGlobal(
        'fetch',
        vi
          .fn<typeof fetch>()
          .mockResolvedValueOnce(new Response(null, { status: 401 }))
          .mockResolvedValueOnce(new Response(JSON.stringify({ data: ['CORP'] }))),
      )
      const corpOnly = mount(AuthView, { global: { plugins: [router] } })
      await flushPromises()
      expect(corpOnly.findAll('button').map((button) => button.text())).toEqual([
        '회사 계정으로 로그인',
      ])
      corpOnly.unmount()
      disposeSession()
      vi.stubGlobal(
        'fetch',
        vi
          .fn<typeof fetch>()
          .mockResolvedValueOnce(new Response(null, { status: 401 }))
          .mockRejectedValueOnce(new Error('offline')),
      )
      const fallback = mount(AuthView, { global: { plugins: [router] } })
      await flushPromises()
      await fallback.get('[data-testid="login-default"]').trigger('click')
      expect(assign).toHaveBeenCalledWith('https://localhost:8082/api/v1/auth/sso/login')
      fallback.unmount()
    })

    it('로그인한 계정이 개발용 테넌트면 로그인 방식을 개발용 계정으로 보여 준다', async () => {
      stubLocks()
      const payload = btoa(
        JSON.stringify({
          sub: '7',
          roles: ['DEVELOPER'],
          exp: Math.floor(Date.now() / 1000) + 900,
        }),
      )
      vi.stubGlobal(
        'fetch',
        vi
          .fn<typeof fetch>()
          .mockResolvedValueOnce(
            new Response(JSON.stringify({ data: { accessToken: `h.${payload}.s` } })),
          )
          .mockResolvedValueOnce(
            new Response(
              JSON.stringify({
                data: {
                  memberId: 7,
                  name: '개발용 사용자',
                  email: 'dev@example.invalid',
                  role: 'DEVELOPER',
                  identityProvider: 'DEV',
                },
              }),
            ),
          ),
      )
      const wrapper = mount(AuthView, { global: { plugins: [router] } })
      await flushPromises()
      expect(wrapper.get('[data-testid="account-type"]').text()).toBe('Microsoft 개발용 계정')
      wrapper.unmount()
    })
  })

  describe('내 정보의 이동할 화면', () => {
    async function mountAs(roles: string[]) {
      vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
      vi.stubEnv('VITE_OPS_URL', 'https://localhost:5174')
      Object.defineProperty(navigator, 'locks', {
        configurable: true,
        value: { request: (_name: string, action: () => Promise<void>) => action() },
      })
      const payload = btoa(
        JSON.stringify({ sub: '1', roles, exp: Math.floor(Date.now() / 1000) + 900 }),
      )
      vi.stubGlobal(
        'fetch',
        vi
          .fn<typeof fetch>()
          .mockResolvedValueOnce(
            new Response(JSON.stringify({ data: { accessToken: `h.${payload}.s` } })),
          )
          .mockResolvedValueOnce(
            new Response(
              JSON.stringify({
                data: {
                  memberId: 1,
                  name: '관리자',
                  email: 'admin@example.invalid',
                  role: roles[0],
                },
              }),
            ),
          ),
      )
      const wrapper = mount(AuthView, { global: { plugins: [router] } })
      await flushPromises()
      return wrapper
    }
    afterEach(() => vi.unstubAllEnvs())

    it('관리자에게 배포 포털과 운영 관리 선택지를 보여 준다', async () => {
      const wrapper = await mountAs(['ADMIN'])
      const portal = wrapper.get('[data-testid="go-portal"]')
      const ops = wrapper.get('[data-testid="go-ops"]')
      expect(portal.text()).toContain('배포 포털')
      expect(portal.attributes('href')).toBe('/apps')
      expect(ops.text()).toContain('운영 관리')
      expect(ops.attributes('href')).toBe('https://localhost:5174')
      expect(ops.attributes('target')).toBeUndefined()
      expect(wrapper.find('h2').text()).toBe('이동할 화면')
      expect(wrapper.text()).not.toContain('사용자 · 역할 관리')
      wrapper.unmount()
    })

    it.each([['DEVELOPER'], ['REVIEWER']])(
      '%s에게는 배포 포털 카드만 제목 없이 보여 준다',
      async (role) => {
        const wrapper = await mountAs([role])
        const portal = wrapper.get('[data-testid="go-portal"]')
        expect(portal.text()).toContain('배포 포털')
        expect(portal.attributes('href')).toBe('/apps')
        expect(wrapper.find('[data-testid="go-ops"]').exists()).toBe(false)
        expect(wrapper.find('h2').exists()).toBe(false)
        expect(wrapper.text()).not.toContain('대시보드로 가기')
        wrapper.unmount()
      },
    )
  })
})
