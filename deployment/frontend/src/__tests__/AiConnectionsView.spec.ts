vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { AiConnection } from '../api/aiConnections'
import router from '../router'
import AiConnectionsView from '../views/AiConnectionsView.vue'

const AUTH = 'https://localhost:8082'
const LIST = `${AUTH}/api/v1/users/me/ai-connections`

const CONNECTIONS: AiConnection[] = [
  {
    connectionId: 'c-1',
    tool: 'CLAUDE_CODE',
    clientId: 'mcp-00000000-0000-0000-0000-00000000c0de',
    connectedAt: '2026-10-20T09:00:00+09:00',
    lastUsedAt: '2026-10-21T10:30:00+09:00',
    expiresAt: '2026-10-28T10:30:00+09:00',
  },
  {
    connectionId: 'c-2',
    tool: 'ETC',
    clientId: 'mcp-00000000-0000-0000-0000-0000000000e7',
    connectedAt: '2026-10-19T09:00:00+09:00',
    lastUsedAt: '2026-10-19T09:00:00+09:00',
    expiresAt: '2026-10-26T09:00:00+09:00',
  },
]

function jsonResponse(status: number, body?: unknown): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function mountView(handler: (url: string, init?: RequestInit) => Response) {
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => handler(String(input), init))
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AiConnectionsView, {
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return { wrapper, fetchMock }
}

beforeEach(() => vi.stubEnv('VITE_AUTH_BASE_URL', AUTH))
afterEach(() => {
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
  document.body.innerHTML = ''
})

describe('AiConnectionsView', () => {
  it('연결된 도구와 연결·마지막 사용·정리 예정 일시를 보여 준다', async () => {
    const { wrapper } = await mountView(() => jsonResponse(200, { data: CONNECTIONS }))

    const items = wrapper.findAll('li')
    expect(items).toHaveLength(2)
    expect(items[0]!.text()).toContain('Claude Code')
    expect(items[0]!.text()).not.toContain('확인되지 않은 앱')
    expect(items[1]!.text()).toContain('확인되지 않은 앱')
    expect(items[0]!.text()).toContain('식별자0000c0de')
    expect(items[0]!.text()).toContain('정리 예정10.28 10:30')
    expect(items[1]!.text()).toContain('기타 도구')
  })

  it('연결을 끊으면 목록에서 빼고, 이미 끊긴 연결도 뺀다', async () => {
    const { wrapper, fetchMock } = await mountView((url, init) => {
      if (url === LIST) return jsonResponse(200, { data: CONNECTIONS })
      if (url === `${LIST}/c-1` && init?.method === 'DELETE') return jsonResponse(204)
      if (url === `${LIST}/c-2` && init?.method === 'DELETE')
        return jsonResponse(404, {
          error: { code: 'ERR-AUTH-05', message: '연결을 찾을 수 없습니다.' },
        })
      throw new Error(`예상하지 못한 호출: ${url}`)
    })

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('연결 해제'))!
      .trigger('click')
    await flushPromises()
    expect(wrapper.findAll('li')).toHaveLength(1)
    expect(fetchMock).toHaveBeenCalledWith(
      `${LIST}/c-1`,
      expect.objectContaining({ method: 'DELETE' }),
    )

    await wrapper.find('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('연결된 AI 도구가 없습니다.')
  })

  it('연결이 없으면 빈 안내를, 불러오지 못하면 다시 시도를 보여 준다', async () => {
    const empty = await mountView(() => jsonResponse(200, { data: [] }))
    expect(empty.wrapper.text()).toContain('연결된 AI 도구가 없습니다.')

    const failed = await mountView(() => jsonResponse(500, {}))
    expect(failed.wrapper.find('[role="alert"]').text()).toContain(
      '연결 목록을 불러오지 못했습니다',
    )
  })
})
