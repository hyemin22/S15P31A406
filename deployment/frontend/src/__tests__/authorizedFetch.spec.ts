import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { authorizedFetch, del, put } from '@/api/http'
const session = vi.hoisted(() => ({
  ensure: vi.fn<() => Promise<void>>(),
  getAccessToken: vi.fn<() => string | null>(),
  invalidate: vi.fn<() => void>(),
}))
vi.mock('@/auth/runtime', () => ({ getSession: () => session }))
beforeEach(() => {
  vi.resetAllMocks()
  session.ensure.mockResolvedValue(undefined)
  session.getAccessToken.mockReturnValue('test-token')
})
afterEach(() => vi.unstubAllGlobals())
describe('인증 API 요청', () => {
  it('Bearer를 전달하고 인증 쿠키는 업무 API에 보내지 않는다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response('{}'))
    vi.stubGlobal('fetch', fetchMock)
    await authorizedFetch('/api/v1/users')
    const options = fetchMock.mock.calls[0]![1] as RequestInit
    expect(new Headers(options.headers).get('Authorization')).toBe('Bearer test-token')
    expect(options.credentials).toBe('omit')
    expect(session.ensure).toHaveBeenCalledOnce()
  })
  it('401이면 세션을 비우고 요청을 자동 재전송하지 않는다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response('{}', { status: 401 }))
    vi.stubGlobal('fetch', fetchMock)
    await expect(authorizedFetch('/api/v1/users')).rejects.toMatchObject({ status: 401 })
    expect(session.invalidate).toHaveBeenCalledOnce()
    expect(fetchMock).toHaveBeenCalledOnce()
  })
  it('403은 로그인 세션을 유지하면서 오류를 반환한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(new Response('{}', { status: 403 })),
    )
    await expect(authorizedFetch('/api/v1/users')).rejects.toMatchObject({ status: 403 })
    expect(session.invalidate).not.toHaveBeenCalled()
  })
  it('토큰이 없으면 API 요청을 보내지 않는다', async () => {
    session.getAccessToken.mockReturnValue(null)
    const fetchMock = vi.fn<typeof fetch>()
    vi.stubGlobal('fetch', fetchMock)
    await expect(authorizedFetch('/api/v1/users')).rejects.toMatchObject({ status: 401 })
    expect(fetchMock).not.toHaveBeenCalled()
  })
  it('DELETE의 204 응답은 JSON 파싱 없이 완료한다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }))
    vi.stubGlobal('fetch', fetchMock)
    await expect(del('/data-sources/1')).resolves.toBeUndefined()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/data-sources/1',
      expect.objectContaining({ method: 'DELETE' }),
    )
  })
  it('PUT 요청에도 Bearer와 JSON 본문을 전달한다', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValue(new Response(JSON.stringify({ data: { id: 1 } })))
    vi.stubGlobal('fetch', fetchMock)
    await expect(put('/data-sources/1', { name: 'test' })).resolves.toEqual({ id: 1 })
    const options = fetchMock.mock.calls[0]![1]!
    expect(options.method).toBe('PUT')
    expect(options.body).toBe('{"name":"test"}')
    expect(new Headers(options.headers).get('Authorization')).toBe('Bearer test-token')
  })
})
