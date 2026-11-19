import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h } from 'vue'
import { mount } from '@vue/test-utils'

import { useVisiblePolling } from '../composables/useVisiblePolling'

let state: DocumentVisibilityState = 'visible'

beforeEach(() => {
  state = 'visible'
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state })
  vi.useFakeTimers()
})

afterEach(() => {
  vi.useRealTimers()
  Reflect.deleteProperty(document, 'visibilityState')
})

function start(intervalMs = 60_000) {
  const run = vi.fn<() => void>()
  const wrapper = mount(
    defineComponent({
      setup() {
        useVisiblePolling(run, intervalMs)
        return () => h('div')
      },
    }),
  )
  return { run, wrapper }
}

function setVisibility(next: DocumentVisibilityState) {
  state = next
  document.dispatchEvent(new Event('visibilitychange'))
}

describe('useVisiblePolling', () => {
  it('탭이 보이는 동안 간격마다 부른다', () => {
    const { run, wrapper } = start()

    vi.advanceTimersByTime(59_999)
    expect(run).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    expect(run).toHaveBeenCalledTimes(1)
    vi.advanceTimersByTime(60_000)
    expect(run).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('숨긴 탭에서는 부르지 않고 다시 보이면 바로 한 번 부른 뒤 간격을 새로 센다', () => {
    const { run, wrapper } = start()

    setVisibility('hidden')
    vi.advanceTimersByTime(10 * 60_000)
    expect(run).not.toHaveBeenCalled()

    setVisibility('visible')
    expect(run).toHaveBeenCalledTimes(1)
    vi.advanceTimersByTime(59_999)
    expect(run).toHaveBeenCalledTimes(1)
    vi.advanceTimersByTime(1)
    expect(run).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('숨긴 탭으로 시작하면 보일 때까지 부르지 않는다', () => {
    state = 'hidden'
    const { run, wrapper } = start()

    vi.advanceTimersByTime(5 * 60_000)
    expect(run).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('컴포넌트가 사라지면 멈추고 탭 전환에도 부르지 않는다', () => {
    const { run, wrapper } = start()
    wrapper.unmount()

    vi.advanceTimersByTime(5 * 60_000)
    setVisibility('hidden')
    setVisibility('visible')
    expect(run).not.toHaveBeenCalled()
  })
})
