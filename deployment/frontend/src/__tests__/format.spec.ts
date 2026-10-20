import { describe, expect, it } from 'vitest'

import { daysSince, formatDateTime } from '@/lib/format'

describe('daysSince', () => {
  const now = new Date('2026-10-20T12:00:00+09:00')

  it('꽉 찬 날 수만 센다', () => {
    expect(daysSince('2026-10-16T12:00:00+09:00', now)).toBe(4)
    expect(daysSince('2026-10-16T12:00:01+09:00', now)).toBe(3)
  })

  it('하루가 안 됐거나 미래 일시면 0이다', () => {
    expect(daysSince('2026-10-20T09:00:00+09:00', now)).toBe(0)
    expect(daysSince('2026-10-21T09:00:00+09:00', now)).toBe(0)
  })
})

describe('formatDateTime', () => {
  it('서버가 준 일시를 MM.DD HH:mm으로 보여준다', () => {
    expect(formatDateTime('2026-10-13T11:02:00+09:00')).toBe('10.13 11:02')
  })
})
