import { afterEach, describe, expect, it, vi } from 'vitest'
import { authorizedFetch } from '../api/http'
vi.mock('../api/http', () => ({ authorizedFetch: vi.fn<typeof authorizedFetch>() }))
import {
  listenForReadiness,
  readinessLaunchUrl,
  readinessPort,
  readinessTools,
} from '../lib/readiness'

type FetchMock = (
  url: string,
  options: RequestInit & { signal: AbortSignal },
) => Promise<ReturnType<typeof response>>

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
  vi.resetAllMocks()
})
function payload(requestId: string, client = 'codex') {
  return {
    requestId,
    client,
    report: {
      schemaVersion: 1,
      checkedAt: new Date().toISOString(),
      tools: Object.fromEntries(Object.keys(readinessTools).map((key) => [key, 'detected'])),
    },
  }
}
function response(data: unknown) {
  return {
    ok: true,
    headers: new Headers({ 'Content-Type': 'application/json' }),
    text: async () => JSON.stringify(data),
  }
}
describe('같은 모달에서 설치 상태 받기', () => {
  const ticket = 'cGF5bG9hZA.' + 'a'.repeat(43)
  const challenge = 'c'.repeat(43)
  function respondTicket() {
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(
        JSON.stringify({
          data: { ticket, expiresAt: new Date(Date.now() + 120000).toISOString() },
        }),
        { headers: { 'Content-Type': 'application/json' } },
      ),
    )
  }
  it('실행 중인 도우미의 검증값으로 새 코드를 받아 로컬 POST 본문에만 전달한다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    respondTicket()
    const fetcher = vi
      .fn<FetchMock>()
      .mockResolvedValueOnce(response({ ...payload(id), identityConnection: { challenge } }))
      .mockResolvedValueOnce(response({ requestId: id, connected: true }))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    listenForReadiness(id, 'codex', result, vi.fn(), 48731)
    await vi.advanceTimersByTimeAsync(750)
    expect(authorizedFetch).toHaveBeenCalledWith(
      '/api/v1/plugins/gscode/identity-tickets',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ requestId: id, challenge }),
      }),
    )
    const [url, options] = fetcher.mock.calls[1]!
    expect(url).toBe(`http://127.0.0.1:48731/check/${id}/identity`)
    expect(options.method).toBe('POST')
    expect(String(options.body)).toBe('ticket=' + ticket)
    expect(options.headers).toBeUndefined()
    expect(url).not.toContain(ticket)
    expect(result).toHaveBeenCalledWith(
      expect.objectContaining({ identityConnection: 'connected' }),
    )
  })
  it('현재 브라우저 인증이 실패해도 설치 확인 결과를 유지하고 연결만 실패로 알린다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    vi.mocked(authorizedFetch).mockRejectedValue(new Error('Login expired'))
    const fetcher = vi
      .fn<FetchMock>()
      .mockResolvedValue(response({ ...payload(id), identityConnection: { challenge } }))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    const timeout = vi.fn<() => void>()
    listenForReadiness(id, 'codex', result, timeout, 48731)
    await vi.advanceTimersByTimeAsync(750)
    expect(result).toHaveBeenCalledWith(
      expect.objectContaining({
        identityConnection: 'failed',
        tools: expect.objectContaining({ git: 'detected' }),
      }),
    )
    expect(fetcher.mock.calls[1]![0]).toBe(`http://127.0.0.1:48731/check/${id}/identity/cancel`)
    expect(timeout).not.toHaveBeenCalled()
  })
  it('구버전 도우미가 새 경로를 거절하면 기존 읽기 전용 확인을 유지한다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    const fetcher = vi
      .fn<FetchMock>()
      .mockResolvedValueOnce({ ...response({}), ok: false, status: 403 } as ReturnType<
        typeof response
      >)
      .mockResolvedValueOnce(response(payload(id)))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    listenForReadiness(id, 'codex', result, vi.fn(), 48731)
    await vi.advanceTimersByTimeAsync(750)
    expect(fetcher.mock.calls[1]![0]).toBe(`http://127.0.0.1:48731/check/${id}`)
    expect(result).toHaveBeenCalledWith(
      expect.objectContaining({ identityConnection: 'unsupported' }),
    )
    expect(authorizedFetch).not.toHaveBeenCalled()
  })
  it('취소 후 발급 응답이 늦게 와도 코드를 도우미에 전달하지 않는다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    let complete!: (value: Response) => void
    vi.mocked(authorizedFetch).mockReturnValue(
      new Promise((resolve) => {
        complete = resolve
      }),
    )
    const fetcher = vi
      .fn<FetchMock>()
      .mockResolvedValue(response({ ...payload(id), identityConnection: { challenge } }))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    const close = listenForReadiness(id, 'codex', result, vi.fn(), 48731)
    await vi.advanceTimersByTimeAsync(750)
    close()
    complete(
      new Response(
        JSON.stringify({
          data: { ticket, expiresAt: new Date(Date.now() + 120000).toISOString() },
        }),
        { headers: { 'Content-Type': 'application/json' } },
      ),
    )
    await vi.advanceTimersByTimeAsync(0)
    expect(
      fetcher.mock.calls.filter(([, options]) => options.method === 'POST').map(([url]) => url),
    ).toEqual([`http://127.0.0.1:48731/check/${id}/identity/cancel`])
    expect(result).not.toHaveBeenCalled()
  })
  it('도우미 기동을 기다린 뒤 loopback에서 결과를 읽고 조회를 종료한다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    const fetcher = vi
      .fn<FetchMock>()
      .mockRejectedValueOnce(new Error('Not started'))
      .mockResolvedValue(response(payload(id)))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    const timeout = vi.fn<() => void>()
    const close = listenForReadiness(id, 'codex', result, timeout, 55001)
    await vi.advanceTimersByTimeAsync(1500)
    expect(result).toHaveBeenCalledOnce()
    expect(fetcher).toHaveBeenCalledWith(
      `http://127.0.0.1:55001/check/${id}/identity`,
      expect.objectContaining({ credentials: 'omit', redirect: 'error', mode: 'cors' }),
    )
    await vi.advanceTimersByTimeAsync(90000)
    expect(fetcher).toHaveBeenCalledTimes(2)
    expect(timeout).not.toHaveBeenCalled()
    close()
  })
  it('다른 요청·도구·오래된 결과는 표시하지 않는다', async () => {
    vi.useFakeTimers()
    const id = crypto.randomUUID()
    const expired = payload(id)
    expired.report.checkedAt = '2000-01-01T00:00:00Z'
    const fetcher = vi
      .fn<FetchMock>()
      .mockResolvedValueOnce(response(payload(crypto.randomUUID())))
      .mockResolvedValueOnce(response(payload(id, 'claude')))
      .mockResolvedValueOnce(response(expired))
      .mockResolvedValue(response(payload(id)))
    vi.stubGlobal('fetch', fetcher)
    const result = vi.fn<Parameters<typeof listenForReadiness>[2]>()
    const close = listenForReadiness(id, 'codex', result, vi.fn<() => void>(), 55001)
    await vi.advanceTimersByTimeAsync(2250)
    expect(result).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(750)
    expect(result).toHaveBeenCalledOnce()
    close()
  })
  it('취소하면 진행 중인 요청을 중단하고 다시 조회하지 않는다', async () => {
    vi.useFakeTimers()
    const fetcher = vi
      .fn<FetchMock>()
      .mockImplementation(
        (_url, options) =>
          new Promise((_resolve, reject) =>
            options.signal.addEventListener('abort', () => reject(new Error('Abort'))),
          ),
      )
    vi.stubGlobal('fetch', fetcher)
    const timeout = vi.fn<() => void>()
    const close = listenForReadiness(
      crypto.randomUUID(),
      'codex',
      vi.fn<Parameters<typeof listenForReadiness>[2]>(),
      timeout,
      55001,
    )
    await vi.advanceTimersByTimeAsync(750)
    close()
    await vi.advanceTimersByTimeAsync(90000)
    expect(fetcher.mock.calls[0]![1].signal.aborted).toBe(true)
    expect(fetcher).toHaveBeenCalledTimes(2)
    expect(fetcher.mock.calls[1]![0]).toContain('/identity/cancel')
    expect(fetcher.mock.calls[1]![1].method).toBe('POST')
    expect(timeout).not.toHaveBeenCalled()
  })
  it('응답이 없으면 90초 뒤 종료한다', async () => {
    vi.useFakeTimers()
    vi.stubGlobal('fetch', vi.fn<FetchMock>().mockRejectedValue(new Error('No helper')))
    const timeout = vi.fn<() => void>()
    listenForReadiness(
      crypto.randomUUID(),
      'codex',
      vi.fn<Parameters<typeof listenForReadiness>[2]>(),
      timeout,
      55001,
    )
    await vi.advanceTimersByTimeAsync(90000)
    expect(timeout).toHaveBeenCalledOnce()
  })
  it('고정 포트를 재사용하고 이전 동적 포트와 요청 검증을 지원한다', () => {
    const port = readinessPort()
    expect(port).toBe(48731)
    expect(readinessPort()).toBe(port)
    expect(
      new URL(readinessLaunchUrl(crypto.randomUUID(), 'codex', port)).searchParams.get('port'),
    ).toBe('48731')
    expect(
      new URL(readinessLaunchUrl(crypto.randomUUID(), 'claude', 55001)).searchParams.get('port'),
    ).toBe('55001')
    expect(() => readinessLaunchUrl('x&command=calc', 'codex', port)).toThrow(
      '설치 확인 요청이 올바르지 않습니다.',
    )
    for (const bad of [80, 48730, 48732, 49151, 65536, 55000.5, NaN])
      expect(() => readinessLaunchUrl(crypto.randomUUID(), 'codex', bad)).toThrow(
        '설치 확인 요청이 올바르지 않습니다.',
      )
  })
})
