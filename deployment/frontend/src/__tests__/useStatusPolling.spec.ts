import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'

import { POLL_INITIAL_MS, POLL_MAX_MS, useStatusPolling } from '../lib/useStatusPolling'

beforeEach(() => {
  vi.useFakeTimers()
})

afterEach(() => {
  vi.useRealTimers()
})

/** [signature]를 보며 도는 타이머를 띄웁니다. refresh가 불릴 때마다 [onRefresh]로 상태를 바꿀 수 있습니다. */
function start(
  initial: string | null,
  onRefresh: (count: number) => string | null | void = () => {},
) {
  const signature = ref<string | null>(initial)
  const refresh = vi.fn<() => Promise<void>>(async () => {
    const next = onRefresh(refresh.mock.calls.length)
    if (next !== undefined) signature.value = next
  })
  const scope = effectScope()
  scope.run(() => useStatusPolling(() => signature.value, refresh))
  return { signature, refresh, scope }
}

describe('useStatusPolling', () => {
  it('진행 중인 배포가 없으면 다시 읽지 않는다', async () => {
    const { refresh, scope } = start(null)

    await vi.advanceTimersByTimeAsync(60_000)
    expect(refresh).not.toHaveBeenCalled()
    scope.stop()
  })

  it('처음 3초 뒤에 읽고, 상태가 그대로면 1.5배씩 늘려 15초까지 기다린다', async () => {
    const { refresh, scope } = start('1:BUILDING')

    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS - 1)
    expect(refresh).toHaveBeenCalledTimes(0)
    await vi.advanceTimersByTimeAsync(1)
    expect(refresh).toHaveBeenCalledTimes(1)
    // 다음은 4.5초 뒤
    await vi.advanceTimersByTimeAsync(4_499)
    expect(refresh).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(refresh).toHaveBeenCalledTimes(2)
    // 6.75초, 10.125초, 그 뒤로는 15초를 넘지 않습니다.
    await vi.advanceTimersByTimeAsync(6_750 + 10_125)
    expect(refresh).toHaveBeenCalledTimes(4)
    await vi.advanceTimersByTimeAsync(POLL_MAX_MS - 1)
    expect(refresh).toHaveBeenCalledTimes(4)
    await vi.advanceTimersByTimeAsync(1)
    expect(refresh).toHaveBeenCalledTimes(5)
    await vi.advanceTimersByTimeAsync(POLL_MAX_MS)
    expect(refresh).toHaveBeenCalledTimes(6)
    scope.stop()
  })

  it('상태가 바뀌면 간격을 처음으로 되돌리고, 끝나면 멈춘다', async () => {
    const { refresh, scope } = start('1:BUILDING', (count) =>
      count === 2 ? '1:DEPLOYING' : count === 3 ? null : undefined,
    )

    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS + 4_500)
    expect(refresh).toHaveBeenCalledTimes(2)
    // 반영 중으로 바뀌었으니 다시 3초 뒤에 읽습니다.
    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS)
    expect(refresh).toHaveBeenCalledTimes(3)
    // 끝났으니 더 읽지 않습니다.
    await vi.advanceTimersByTimeAsync(60_000)
    expect(refresh).toHaveBeenCalledTimes(3)
    scope.stop()
  })

  it('읽다가 실패해도 마지막 상태로 계속 읽는다', async () => {
    const signature = ref<string | null>('1:BUILDING')
    const refresh = vi.fn<() => Promise<void>>(async () => {
      throw new Error('네트워크 오류')
    })
    const scope = effectScope()
    scope.run(() => useStatusPolling(() => signature.value, refresh))

    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS + 4_500)
    expect(refresh).toHaveBeenCalledTimes(2)
    scope.stop()
  })

  it('화면을 떠나면(범위가 끝나면) 멈춘다', async () => {
    const { refresh, scope } = start('1:BUILDING')

    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS)
    expect(refresh).toHaveBeenCalledTimes(1)
    scope.stop()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(refresh).toHaveBeenCalledTimes(1)
  })

  it('나중에 배포가 시작되면 그때부터 읽는다', async () => {
    const { signature, refresh, scope } = start(null)

    signature.value = '1:BUILDING'
    await nextTick()
    await vi.advanceTimersByTimeAsync(POLL_INITIAL_MS)
    expect(refresh).toHaveBeenCalledTimes(1)
    scope.stop()
  })
})
