// 화면이 세션의 info를 ref로 꺼내 쓰므로 실제 ref로 흉내 냅니다.
vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const info = ref({
    memberId: '11',
    name: '홍길동',
    email: 'hong@example.invalid',
    roles: ['DEVELOPER'],
  })
  return {
    getSession: () => ({
      ensure: async () => {},
      getAccessToken: () => 'test-access-token',
      invalidate: vi.fn<() => void>(),
      info,
    }),
  }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import router from '../router'
import OAuthConsentView from '../views/OAuthConsentView.vue'

const AUTH = 'https://localhost:8082'

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function mountView(query: Record<string, string>, client: Response) {
  const fetchMock = vi.fn<typeof fetch>(async (input) => {
    if (String(input) === `${AUTH}/api/v1/oauth/clients/mcp-1`) return client
    throw new Error(`예상하지 못한 호출: ${String(input)}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  await router.push({ path: '/oauth/consent', query })
  const wrapper = mount(OAuthConsentView, {
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

const QUERY = { client_id: 'mcp-1', scope: 'mcp', state: 'consent-state' }
const CLAUDE = {
  clientId: 'mcp-1',
  clientName: 'Claude Code',
  tool: 'CLAUDE_CODE',
  redirectUris: ['http://localhost:33418/callback'],
}

beforeEach(() => vi.stubEnv('VITE_AUTH_BASE_URL', AUTH))
afterEach(() => {
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
  document.body.innerHTML = ''
})

describe('OAuthConsentView', () => {
  it('도구와 내 계정을 보여 주고, 동의는 범위를 담아 인증 서버로 제출한다', async () => {
    const wrapper = await mountView(QUERY, jsonResponse(200, { data: CLAUDE }))

    expect(wrapper.find('[data-testid="client-name"]').text()).toBe('Claude Code')
    expect(wrapper.text()).toContain('이 PC(localhost:33418)의 도구')
    expect(wrapper.text()).toContain('홍길동 (hong@example.invalid)')
    expect(wrapper.find('[data-testid="unknown-warning"]').exists()).toBe(false)

    const [deny, approve] = wrapper.findAll('form')
    for (const form of [deny!, approve!]) {
      expect(form.attributes('action')).toBe(`${AUTH}/oauth2/authorize`)
      expect(form.attributes('method')).toBe('post')
      expect(form.find('input[name="client_id"]').element).toHaveProperty('value', 'mcp-1')
      expect(form.find('input[name="state"]').element).toHaveProperty('value', 'consent-state')
    }
    // 거절은 범위 없이 보내 인증 서버가 access_denied로 처리합니다.
    expect(deny!.find('input[name="scope"]').exists()).toBe(false)
    expect(approve!.find('input[name="scope"]').element).toHaveProperty('value', 'mcp')
  })

  it('알려진 이름이 아닌 도구는 확인되지 않은 앱으로 표시한다', async () => {
    const wrapper = await mountView(
      QUERY,
      jsonResponse(200, { data: { ...CLAUDE, clientName: 'Unknown Agent', tool: 'ETC' } }),
    )

    expect(wrapper.text()).toContain('확인되지 않은 앱')
    expect(wrapper.find('[data-testid="unknown-warning"]').exists()).toBe(true)
  })

  it('정리된 도구나 요청 정보가 없으면 다시 연결하라고 안내하고 제출 버튼을 두지 않는다', async () => {
    const gone = await mountView(
      QUERY,
      jsonResponse(404, { error: { code: 'ERR-AUTH-06', message: '등록되지 않은 도구입니다.' } }),
    )
    expect(gone.find('[role="alert"]').text()).toContain('AI 도구에서 다시 연결해 주세요')
    expect(gone.find('form').exists()).toBe(false)

    const missing = await mountView({ scope: 'mcp' }, jsonResponse(200, { data: CLAUDE }))
    expect(missing.find('[role="alert"]').text()).toContain('연결 요청 정보가 없습니다')
  })
})
