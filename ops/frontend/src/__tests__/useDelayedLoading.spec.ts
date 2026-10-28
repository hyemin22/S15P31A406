import { afterEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'
import { useDelayedLoading } from '@/composables/useDelayedLoading'

function start(initial: boolean, delayMs = 150) {
  const loading = ref(initial)
  const scope = effectScope()
  const visible = scope.run(() => useDelayedLoading(loading, delayMs))!
  return { loading, scope, visible }
}

afterEach(() => {
  vi.useRealTimers()
})

describe('useDelayedLoading', () => {
  it('로딩이 지연보다 길게 이어질 때만 켜지고, 끝나면 바로 꺼진다', async () => {
    vi.useFakeTimers()
    const { loading, scope, visible } = start(true)

    vi.advanceTimersByTime(149)
    expect(visible.value).toBe(false)
    vi.advanceTimersByTime(1)
    expect(visible.value).toBe(true)

    loading.value = false
    await nextTick()
    expect(visible.value).toBe(false)
    scope.stop()
  })

  it('지연 안에 끝난 로딩은 한 번도 보여 주지 않는다', async () => {
    vi.useFakeTimers()
    const { loading, scope, visible } = start(true)

    vi.advanceTimersByTime(100)
    loading.value = false
    await nextTick()
    vi.advanceTimersByTime(500)
    expect(visible.value).toBe(false)
    scope.stop()
  })

  it('화면을 떠나면 남은 타이머를 멈춘다', () => {
    vi.useFakeTimers()
    const { scope, visible } = start(true)

    scope.stop()
    vi.advanceTimersByTime(500)
    expect(visible.value).toBe(false)
  })

  it('지연을 0으로 주면 바로 켠다', () => {
    const { scope, visible } = start(true, 0)
    expect(visible.value).toBe(true)
    scope.stop()
  })
})
