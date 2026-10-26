// 메뉴 강조는 로그인 회원과 화면이 받은 프로젝트로 정해집니다. 회원 ID는 테스트마다 바꿉니다.
vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = {
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: () => {},
    logout: async () => {},
    info: ref<Record<string, unknown> | null>(null),
    busy: ref(false),
    error: ref(''),
  }
  return { getSession: () => session }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { getSession } from '@/auth/runtime'

import type { ProjectDetail } from '../api/project'
import App from '../App.vue'
import router from '../router'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: '지역별 판매량',
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: 'gscode/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode/sales-dashboard',
  repoCloneUrl: 'https://gitlab.example.com/gscode/sales-dashboard.git',
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  deployImageName: null,
  developImageName: null,
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function signIn(memberId: string) {
  getSession().info.value = {
    memberId,
    name: '홍길동',
    email: 'developer@example.invalid',
    roles: ['DEVELOPER'],
    expiresAt: Date.now() + 900000,
  }
}

const wrappers: VueWrapper[] = []
beforeEach(() => signIn('11'))
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  vi.unstubAllGlobals()
})

async function mountAt(path: string) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, { global: { plugins: [router] } })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

/** 주 메뉴에서 현재 위치로 표시된 메뉴 이름 */
function currentMenus(wrapper: VueWrapper): string[] {
  return wrapper
    .findAll('nav[aria-label="주 메뉴"] a[aria-current=page]')
    .map((link) => link.text())
}

describe('AppLayout 주 메뉴', () => {
  it('앱 제작자가 앱 상세를 보면 대시보드를 강조하고 앱 스토어는 강조하지 않는다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: PROJECT })),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['대시보드'])
  })

  it('제작자가 아니면 앱 상세에서 앱 스토어를 강조한다', async () => {
    signIn('99')
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: PROJECT })),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })

  it('프로젝트를 받기 전에는 어느 메뉴도 강조하지 않고, 받으면 제작자에 맞춰 강조한다', async () => {
    let respond: (response: Response) => void = () => {}
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(() => new Promise((resolve) => (respond = resolve))),
    )
    const wrapper = await mountAt('/apps/3')
    expect(currentMenus(wrapper)).toEqual([])

    respond(jsonResponse(200, { data: PROJECT }))
    await flushPromises()
    expect(currentMenus(wrapper)).toEqual(['대시보드'])
  })

  it('앱을 찾지 못하면 앱 스토어를 강조한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () =>
        jsonResponse(404, { error: { code: 'ERR-PROJ-01', message: '없습니다.' } }),
      ),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })

  it('제작자의 앱 상세에서 앱 스토어로 옮기면 앱 스토어를 강조한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async (input) =>
        String(input).startsWith('/api/v1/projects?')
          ? jsonResponse(200, { data: [], page: 1, totalCount: 0 })
          : jsonResponse(200, { data: PROJECT }),
      ),
    )
    const wrapper = await mountAt('/apps/3')
    expect(currentMenus(wrapper)).toEqual(['대시보드'])

    await router.push('/apps')
    await flushPromises()
    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })
})
