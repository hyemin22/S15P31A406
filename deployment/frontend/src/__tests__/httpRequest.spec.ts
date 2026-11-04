import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const session = vi.hoisted(() => ({
  ensure: vi.fn<() => Promise<void>>(),
  getAccessToken: vi.fn<() => string | null>(),
  invalidate: vi.fn<() => void>(),
}))
vi.mock('../auth/runtime', () => ({ getSession: () => session }))
import { authorizedFetch, get, getBlob, postForm, type RequestObservation } from '../api/http'

beforeEach(() => {
  session.ensure.mockResolvedValue()
  session.getAccessToken.mockReturnValue('fixture-token')
  vi.stubGlobal('fetch', vi.fn<typeof fetch>())
})
afterEach(() => {
  vi.restoreAllMocks()
  vi.resetAllMocks()
  vi.unstubAllGlobals()
})

describe('첨부와 설치기 요청의 인증·시간 제한', () => {
  it('문의 첨부 업로드의 300초 제한과 multipart 본문을 유지한다', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    const form = new FormData()
    form.append('file', new Blob(['fixture']), 'fixture.txt')
    vi.mocked(fetch).mockResolvedValue(Response.json({ data: { attachmentId: 1 } }))
    expect(await postForm('/inquiries/1/attachments', form, 300_000)).toEqual({ attachmentId: 1 })
    expect(timeout).toHaveBeenCalledWith(300_000)
    const init = vi.mocked(fetch).mock.calls[0]![1]!
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer fixture-token')
    expect(init.credentials).toBe('omit')
    expect(init.body).toBe(form)
    expect(new Headers(init.headers).has('Content-Type')).toBe(false)
  })

  it('문의 첨부 다운로드의 300초 제한과 인증을 유지한다', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    vi.mocked(fetch).mockResolvedValue(new Response('fixture'))
    expect(await (await getBlob('/api/v1/inquiries/1/attachments/1', 300_000)).text()).toBe(
      'fixture',
    )
    expect(timeout).toHaveBeenCalledWith(300_000)
    const init = vi.mocked(fetch).mock.calls[0]![1]!
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer fixture-token')
    expect(init.credentials).toBe('omit')
  })

  it('설치기 티켓의 60초 제한과 인증·응답 시간 측정을 유지한다', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    vi.spyOn(performance, 'now')
      .mockReturnValueOnce(100)
      .mockReturnValueOnce(130)
      .mockReturnValueOnce(180)
    vi.mocked(fetch).mockResolvedValue(Response.json({ data: {} }))
    const onTiming = vi.fn<NonNullable<RequestObservation['onTiming']>>()
    const controller = new AbortController()
    await authorizedFetch(
      '/api/v1/plugins/gscode/download-tickets',
      {
        method: 'POST',
        signal: controller.signal,
      },
      { timeoutMs: 60_000, onTiming },
    )
    expect(timeout).toHaveBeenCalledWith(60_000)
    expect(onTiming).toHaveBeenCalledWith({ authenticationMs: 30, responseHeadersMs: 50 })
    const signal = vi.mocked(fetch).mock.calls[0]![1]!.signal!
    expect(signal.aborted).toBe(false)
    controller.abort()
    expect(signal.aborted).toBe(true)
  })

  it('일반 API는 기본 12초 제한과 401 세션 무효화를 유지한다', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    vi.mocked(fetch).mockResolvedValue(
      Response.json({ error: { code: 'ERR-AUTH-03' } }, { status: 401 }),
    )
    await expect(get('/projects')).rejects.toMatchObject({ status: 401, code: 'ERR-AUTH-03' })
    expect(timeout).toHaveBeenCalledWith(12_000)
    expect(session.invalidate).toHaveBeenCalledOnce()
  })
})
