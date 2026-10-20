import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { disposeSession } from '@/auth/runtime'

import App from '../App.vue'
import router from '../router'

const wrappers: VueWrapper[] = []
beforeEach(() => {
  disposeSession()
  vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
  Object.defineProperty(navigator, 'locks', {
    configurable: true,
    value: { request: (_name: string, action: () => Promise<void>) => action() },
  })
  const token = `h.${btoa(JSON.stringify({ sub: '42', roles: ['ADMIN'], exp: Math.floor(Date.now() / 1000) + 900 }))}.s`
  vi.stubGlobal(
    'fetch',
    vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(new Response(JSON.stringify({ data: { accessToken: token } })))
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            data: {
              memberId: 42,
              name: '테스트 관리자',
              email: 'admin@example.invalid',
              role: 'ADMIN',
            },
          }),
        ),
      ),
  )
})
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  disposeSession()
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
})

async function mountAt(path: string) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    global: { plugins: [router, createPinia()] },
  })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

describe('App', () => {
  it('홈 경로에 들어오면 회사 계정 로그인 화면으로 이동한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 401 })),
    )
    const wrapper = await mountAt('/')

    expect(router.currentRoute.value.name).toBe('auth')
    expect(wrapper.find('h1').text()).toBe('개발 · 배포 · 운영 플랫폼')
    wrapper.unmount()
  })

  it('대기 탭은 승인 대기 중인 요청을 오래 기다린 순서로 보여준다', async () => {
    const wrapper = await mountAt('/approvals')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(3)
    expect(rows[0]?.text()).toContain('차량 비용 관리')
    expect(rows[0]?.text()).toContain('참고 4')
    expect(rows[1]?.text()).toContain('최초 배포')
    expect(rows[0]?.find('a').attributes('href')).toBe('/approvals/102')
  })

  it('처리 완료 탭은 판정과 의견을 보여준다', async () => {
    const wrapper = await mountAt('/approvals?tab=decided')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(3)
    expect(rows[0]?.text()).toContain('승인')
    expect(rows[1]?.text()).toContain('보완 요청')
    expect(rows[1]?.text()).toContain('차량 번호가 그대로 보입니다')
    expect(rows[2]?.text()).toContain('반려')
  })

  it('승인 검토 경로에서 요청 내용과 검사 결과를 보여준다', async () => {
    const wrapper = await mountAt('/approvals/101')

    expect(router.currentRoute.value.name).toBe('approval-review')
    expect(wrapper.find('h2').text()).toBe('판매량 대시보드 v1.3.8')
    expect(wrapper.text()).toContain('sales_daily, region_master (신규)')
    expect(wrapper.text()).toContain('테스트 50 / 50')
  })
})
