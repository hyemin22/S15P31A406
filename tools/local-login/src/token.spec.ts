import { describe, expect, it } from 'vitest'

import { decodeAccessToken, formatRemaining } from './token'

function jwt(claims: object): string {
  const encode = (value: object) => Buffer.from(JSON.stringify(value)).toString('base64url')
  return `${encode({ alg: 'RS256' })}.${encode(claims)}.signature`
}

describe('decodeAccessToken', () => {
  it('회원 ID, 역할, 세션 ID, 만료 시각을 읽는다', () => {
    const claims = decodeAccessToken(
      jwt({ sub: '7', roles: ['REVIEWER'], sid: 'session-1', exp: 1_800_000_000, token_use: 'access' }),
    )

    expect(claims).toEqual({
      memberId: '7',
      roles: ['REVIEWER'],
      sessionId: 'session-1',
      expiresAt: new Date(1_800_000_000 * 1000),
    })
  })

  it('JWT 형식이 아니거나 필수 클레임이 없으면 오류를 던진다', () => {
    expect(() => decodeAccessToken('not-a-jwt')).toThrow()
    expect(() => decodeAccessToken(jwt({ sub: '7', exp: 1_800_000_000 }))).toThrow()
  })
})

describe('formatRemaining', () => {
  const now = new Date('2026-10-20T00:00:00Z')

  it('남은 시간을 분과 초로 보여 준다', () => {
    expect(formatRemaining(new Date('2026-10-20T00:14:30Z'), now)).toBe('14분 30초')
    expect(formatRemaining(new Date('2026-10-20T00:00:45Z'), now)).toBe('45초')
  })

  it('지났으면 만료됨을 보여 준다', () => {
    expect(formatRemaining(now, now)).toBe('만료됨')
  })
})
