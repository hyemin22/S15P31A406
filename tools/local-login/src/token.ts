// 플랫폼 액세스 JWT의 클레임을 화면에 보여 주려고 읽습니다. 서명은 검증하지 않습니다(검증은 각 백엔드가 합니다).

export interface AccessClaims {
  memberId: string
  roles: string[]
  sessionId: string
  expiresAt: Date
}

export function decodeAccessToken(token: string): AccessClaims {
  const payload = token.split('.')[1]
  if (!payload) throw new Error('JWT 형식이 아닙니다.')
  const claims = JSON.parse(decodeBase64Url(payload)) as {
    sub?: string
    roles?: string[]
    sid?: string
    exp?: number
  }
  if (!claims.sub || !claims.sid || typeof claims.exp !== 'number') {
    throw new Error('플랫폼 액세스 JWT의 필수 클레임이 없습니다.')
  }
  return {
    memberId: claims.sub,
    roles: claims.roles ?? [],
    sessionId: claims.sid,
    expiresAt: new Date(claims.exp * 1000),
  }
}

/** 만료까지 남은 시간을 "14분 30초"처럼 돌려줍니다. 이미 지났으면 "만료됨"입니다. */
export function formatRemaining(expiresAt: Date, now: Date = new Date()): string {
  const seconds = Math.floor((expiresAt.getTime() - now.getTime()) / 1000)
  if (seconds <= 0) return '만료됨'
  const minutes = Math.floor(seconds / 60)
  return minutes > 0 ? `${minutes}분 ${seconds % 60}초` : `${seconds}초`
}

function decodeBase64Url(value: string): string {
  const base64 = value.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(value.length / 4) * 4, '=')
  const bytes = Uint8Array.from(atob(base64), (char) => char.charCodeAt(0))
  return new TextDecoder().decode(bytes)
}
