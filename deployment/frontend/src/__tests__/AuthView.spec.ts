import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { disposeSession } from '@/auth/runtime'
import AuthView from '../views/AuthView.vue'

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/login', component: AuthView }],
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
})
