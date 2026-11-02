import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { reloginOnUnauthorized } from '../lib/session'

describe('reloginOnUnauthorized', () => {
  const reload = vi.fn<() => void>()

  beforeEach(() => {
    sessionStorage.clear()
    vi.stubGlobal('location', { ...window.location, reload })
  })

  afterEach(() => {
    reload.mockReset()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('401이 아니면 그대로 둔다', () => {
    expect(reloginOnUnauthorized(new Response(null, { status: 500 }))).toBe(false)
    expect(reload).not.toHaveBeenCalled()
  })

  it('401이면 화면을 다시 열어 로그인으로 보낸다', () => {
    expect(reloginOnUnauthorized(new Response(null, { status: 401 }))).toBe(true)
    expect(reload).toHaveBeenCalledOnce()
  })

  it('방금 다시 보냈으면 또 보내지 않고, 시간이 지나면 다시 보낸다', () => {
    vi.useFakeTimers()
    expect(reloginOnUnauthorized(new Response(null, { status: 401 }))).toBe(true)
    expect(reloginOnUnauthorized(new Response(null, { status: 401 }))).toBe(false)
    expect(reload).toHaveBeenCalledOnce()
    vi.advanceTimersByTime(60_000)
    expect(reloginOnUnauthorized(new Response(null, { status: 401 }))).toBe(true)
    expect(reload).toHaveBeenCalledTimes(2)
  })
})
