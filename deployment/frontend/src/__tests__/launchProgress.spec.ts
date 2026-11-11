import { afterEach, expect, it, vi } from 'vitest'
import { listenForLaunchProgress } from '../lib/launchProgress'
import { planLaunchUrl } from '../lib/launcher'

type FetchMock = (
  url: string,
  options: RequestInit & { signal: AbortSignal },
) => Promise<ReturnType<typeof response>>

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})
const id = 'e01b676f-665c-4169-aa56-3656d19feb71'
it.each(['busy', 'startFailed'])('%s이면 안내 후 조회를 종료한다', async (terminal) => {
  vi.useFakeTimers()
  const fetcher = vi.fn<FetchMock>().mockResolvedValue(response(terminal))
  vi.stubGlobal('fetch', fetcher)
  const state = vi.fn<Parameters<typeof listenForLaunchProgress>[3]>()
  const timeout = vi.fn<() => void>()
  listenForLaunchProgress(id, 'claude', 48731, state, timeout)
  await vi.advanceTimersByTimeAsync(600000)
  expect(state).toHaveBeenCalledExactlyOnceWith(terminal)
  expect(fetcher).toHaveBeenCalledOnce()
  expect(timeout).not.toHaveBeenCalled()
})
function response(state: string, requestId = id) {
  return {
    ok: true,
    headers: new Headers({ 'Content-Type': 'application/json' }),
    text: async () =>
      JSON.stringify({ requestId, client: 'claude', state, updatedAt: new Date().toISOString() }),
  }
}
it('상태를 계속 조회하다 앱 열기 요청이 확인되면 종료한다', async () => {
  vi.useFakeTimers()
  const fetcher = vi
    .fn<FetchMock>()
    .mockResolvedValueOnce(response('checking'))
    .mockResolvedValueOnce(response('connecting'))
    .mockResolvedValue(response('requested'))
  vi.stubGlobal('fetch', fetcher)
  const state = vi.fn<Parameters<typeof listenForLaunchProgress>[3]>()
  const timeout = vi.fn<() => void>()
  listenForLaunchProgress(id, 'claude', 55001, state, timeout)
  await vi.advanceTimersByTimeAsync(600000)
  expect(state.mock.calls.map((call) => call[0])).toEqual(['checking', 'connecting', 'requested'])
  expect(fetcher).toHaveBeenCalledTimes(3)
  expect(timeout).not.toHaveBeenCalled()
  expect(fetcher.mock.calls[0]![1]).toMatchObject({ credentials: 'omit', redirect: 'error' })
})
it('다른 요청·알 수 없는 상태는 무시하고 미응답 시간을 제한한다', async () => {
  vi.useFakeTimers()
  vi.stubGlobal(
    'fetch',
    vi
      .fn<FetchMock>()
      .mockResolvedValueOnce(response('requested', 'other'))
      .mockResolvedValue(response('secret')),
  )
  const state = vi.fn<Parameters<typeof listenForLaunchProgress>[3]>()
  const timeout = vi.fn<() => void>()
  listenForLaunchProgress(id, 'claude', 55001, state, timeout)
  await vi.advanceTimersByTimeAsync(60000)
  expect(state).not.toHaveBeenCalled()
  expect(timeout).toHaveBeenCalledOnce()
})
it('화면 종료 시 미완료 요청을 취소한다', async () => {
  vi.useFakeTimers()
  const fetcher = vi.fn<FetchMock>().mockImplementation(
    (_url, options) =>
      new Promise((_resolve, reject) => {
        options.signal.addEventListener('abort', () => reject(new Error('Abort')))
      }),
  )
  vi.stubGlobal('fetch', fetcher)
  const timeout = vi.fn<() => void>()
  const stop = listenForLaunchProgress(
    id,
    'claude',
    55001,
    vi.fn<Parameters<typeof listenForLaunchProgress>[3]>(),
    timeout,
  )
  await vi.advanceTimersByTimeAsync(750)
  stop()
  await vi.advanceTimersByTimeAsync(600000)
  expect(fetcher).toHaveBeenCalledOnce()
  expect(fetcher.mock.calls[0]![1].signal.aborted).toBe(true)
  expect(timeout).not.toHaveBeenCalled()
})
it('고정 포트와 이전 동적 포트만 기획 URI에 담는다', () => {
  expect(
    new URL(planLaunchUrl('앱', id, false, 'codex', 48731)).searchParams.get('progressPort'),
  ).toBe('48731')
  expect(
    new URL(planLaunchUrl('앱', id, false, 'claude', 55001)).searchParams.get('progressPort'),
  ).toBe('55001')
  for (const port of [80, 48730, 48732, 49151, 65536, 48731.5, NaN])
    expect(() => planLaunchUrl('앱', id, false, 'codex', port)).toThrow(
      '진행 상태 연결 포트가 올바르지 않습니다.',
    )
})
