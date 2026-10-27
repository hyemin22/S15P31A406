// 앱 주소의 플랫폼 머리말(ADR 0024). 머리말과 iframe 안의 앱은 같은 출처이므로 앱 코드도 이 화면을 읽을 수 있습니다.
// 그래서 이 화면은 플랫폼 토큰을 갖지 않고, 인증 서버의 앱 접근 경로(/_gscode/auth/*)로 이름·역할만 받습니다.
import { roleLabels, type UserRole } from '@/api/roles'
import { PORTAL_RETURN_PARAM } from '@/lib/appFrame'

/** 앱이 머리말에 제목을 바꿔 달라고 보내는 메시지 종류입니다. `{ type: 'gscode:set-title', title: '...' }` */
export const SET_TITLE_MESSAGE = 'gscode:set-title'
/** 탭 제목 최대 길이(글자). 넘으면 자릅니다. */
export const MAX_TITLE_LENGTH = 80
/** 탭 제목 오른쪽에 늘 붙는 회사 이름입니다. */
export const TITLE_SUFFIX = ' | GS칼텍스'
/** 확인용(개발) 주소에서 제목과 회사 이름 사이에 붙는 표시입니다. */
export const PREVIEW_MARK = ' (Preview)'

export interface ShellSession {
  appName: string
  memberName: string
  roleLabel: string
  homeUrl: string | null
  /** 확인용(개발) 주소면 true, 공개 주소면 false. 인증 서버가 알려 주지 않으면 null입니다. */
  preview: boolean | null
}

/** 로그인 뒤에만 포털의 고정 앱 보기 경로로 복귀합니다. 임의 주소·다른 사이트는 받지 않습니다. */
export function portalReturnUrl(
  location: Pick<Location, 'hostname' | 'search'>,
  session: ShellSession | null,
) {
  if (!session?.homeUrl) return null
  const values = new URLSearchParams(location.search).getAll(PORTAL_RETURN_PARAM)
  if (
    values.length !== 1 ||
    !/^\/apps\/[1-9]\d*\/view\?environment=(live|preview)$/.test(values[0] || '')
  )
    return null
  const portal = new URL(session.homeUrl)
  const labels = location.hostname.split('.')
  const baseDomain = labels.slice(labels[1] === 'dev' ? 2 : 1).join('.')
  if (
    portal.protocol !== 'https:' ||
    portal.username ||
    portal.password ||
    portal.pathname !== '/' ||
    portal.search ||
    portal.hash ||
    !(
      portal.hostname === baseDomain ||
      (baseDomain.endsWith('.localhost') && portal.hostname === 'localhost')
    )
  )
    return null
  return new URL(values[0]!, portal).href
}

/**
 * iframe에 띄울 주소입니다. 주소창의 경로·쿼리·해시를 그대로 넘기되 항상 같은 출처의 절대 주소로 만듭니다.
 * 경로가 `//`로 시작해도 다른 사이트로 해석되지 않고, 플랫폼 예약 경로(/_gscode/)는 앱의 첫 화면으로 바꿉니다.
 */
export function frameSource(location: Pick<Location, 'origin' | 'pathname' | 'search' | 'hash'>) {
  if (location.pathname.startsWith('/_gscode/')) return location.origin + '/'
  return location.origin + location.pathname + location.search + location.hash
}

// 제어 문자와 글자 방향을 바꾸는 문자(탭 제목으로 다른 사이트처럼 보이게 하는 데 쓰임)는 지웁니다.
const UNSAFE_TITLE = /[\p{Cc}‎‏‪-‮⁦-⁩]/gu

/** 앱이 보낸 제목을 탭 제목으로 쓸 수 있게 다듬습니다. 빈 값이면 앱 이름으로 돌아갑니다. */
export function cleanTitle(value: string) {
  const title = value.replace(UNSAFE_TITLE, ' ').replace(/\s+/g, ' ').trim()
  return Array.from(title).slice(0, MAX_TITLE_LENGTH).join('')
}

const COMPANY_SUFFIX = /\|\s*GS칼텍스$/
const PREVIEW_TEXT = /\(\s*preview\s*\)/i

/**
 * 탭 제목을 `<제목> | GS칼텍스`로 만듭니다. 제목이 없으면 `GSCode`, 이미 `| GS칼텍스`로 끝나면 그대로 둡니다.
 * 확인용 주소면 `<제목> (Preview) | GS칼텍스`이고, 제목에 이미 `(Preview)`가 있으면 다시 붙이지 않습니다.
 */
export function tabTitle(title: string | null | undefined, preview = false) {
  const base = title || 'GSCode'
  if (!preview) return COMPANY_SUFFIX.test(base) ? base : base + TITLE_SUFFIX
  const head = base.replace(COMPANY_SUFFIX, '').trim() || 'GSCode'
  return (PREVIEW_TEXT.test(head) ? head : head + PREVIEW_MARK) + TITLE_SUFFIX
}

/**
 * 이 머리말의 iframe 안 문서가 같은 출처에서 보낸 제목 메시지만 받습니다.
 * 받을 메시지가 아니면 null, 받았으면 다듬은 제목(빈 문자열이면 앱 이름으로 복귀)을 돌려줍니다.
 */
export function requestedTitle(
  event: Pick<MessageEvent, 'data' | 'origin' | 'source'>,
  frame: Window | null | undefined,
  origin: string,
): string | null {
  if (!frame || event.source !== frame || event.origin !== origin) return null
  const data: unknown = event.data
  if (typeof data !== 'object' || data === null) return null
  const message = data as { type?: unknown; title?: unknown }
  if (message.type !== SET_TITLE_MESSAGE || typeof message.title !== 'string') return null
  return cleanTitle(message.title)
}

/**
 * 호스트 이름이 확인용(개발) 주소 `<도메인>.dev.<기본 도메인>`인지 봅니다(ADR 0016, `dev`는 플랫폼 예약어).
 * 인증 서버가 주소 종류를 알려 주지 않을 때만 씁니다. `sales-dev.<기본 도메인>`은 `sales-dev` 앱의 공개 주소입니다.
 */
export function isPreviewHost(hostname: string) {
  const labels = hostname.toLowerCase().split('.')
  return labels.length >= 3 && labels[1] === 'dev'
}

/** 인증 서버의 응답을 확인합니다. 형식이 다르면 null(사용자 영역을 숨김)입니다. */
export function parseSession(body: unknown): ShellSession | null {
  if (typeof body !== 'object' || body === null) return null
  const value = body as Record<string, unknown>
  if (
    typeof value.appName !== 'string' ||
    typeof value.memberName !== 'string' ||
    typeof value.role !== 'string'
  )
    return null
  return {
    appName: cleanTitle(value.appName),
    memberName: value.memberName,
    roleLabel: roleLabels[value.role as UserRole] ?? '',
    homeUrl: typeof value.homeUrl === 'string' ? httpsUrl(value.homeUrl) : null,
    preview: value.environment === 'DEV' ? true : value.environment === 'PROD' ? false : null,
  }
}

function httpsUrl(value: string) {
  try {
    const url = new URL(value)
    return url.protocol === 'https:' && !url.username && !url.password ? url.href : null
  } catch {
    return null
  }
}

/** 로그인 사용자와 앱 이름을 읽습니다. 앱 접근 인증이 없는 환경(로컬)이나 실패하면 null입니다. */
export async function loadSession(fetcher: typeof fetch = fetch): Promise<ShellSession | null> {
  try {
    const response = await fetcher('/_gscode/auth/session', {
      credentials: 'same-origin',
      cache: 'no-store',
      headers: { Accept: 'application/json' },
    })
    if (!response.ok || !response.headers.get('Content-Type')?.includes('application/json'))
      return null
    return parseSession(await response.json())
  } catch {
    return null
  }
}

/** 앱 주소의 로그인 세션을 끝냅니다. 같은 로그인 세션의 플랫폼·다른 앱도 다음 요청부터 로그아웃됩니다. */
export async function logout(fetcher: typeof fetch = fetch) {
  const response = await fetcher('/_gscode/auth/logout', {
    method: 'POST',
    credentials: 'same-origin',
  })
  if (response.status !== 204) throw new Error('로그아웃하지 못했습니다. 다시 시도해 주세요.')
}

/**
 * iframe 안 앱이 이동하면 주소창을 같은 경로로 맞춥니다. 새로고침하거나 주소를 복사해도 같은 화면이 열립니다.
 * 기록을 새로 쌓지 않고(replaceState) 뒤로 가기는 브라우저가 iframe 기록으로 처리합니다.
 */
export function followFrame(frame: HTMLIFrameElement, top: Window = window) {
  const sync = () => {
    let location: Location
    try {
      location = frame.contentWindow!.location
      if (location.origin !== top.location.origin) return
    } catch {
      // 앱이 다른 출처(로그인 등)로 이동한 동안은 읽을 수 없습니다.
      return
    }
    const next = location.pathname + location.search + location.hash
    const current = top.location.pathname + top.location.search + top.location.hash
    if (next !== current && !location.pathname.startsWith('/_gscode/'))
      top.history.replaceState(top.history.state, '', next)
  }
  const watch = () => {
    sync()
    let view: Window
    try {
      view = frame.contentWindow!
      if (view.location.origin !== top.location.origin) return
    } catch {
      return
    }
    // SPA 앱의 화면 이동(pushState·replaceState)과 뒤로 가기·해시 이동을 따라갑니다.
    view.addEventListener('popstate', sync)
    view.addEventListener('hashchange', sync)
    for (const name of ['pushState', 'replaceState'] as const) {
      const original = view.history[name]
      view.history[name] = function (this: History, ...args: Parameters<History['pushState']>) {
        const result = original.apply(this, args)
        sync()
        return result
      }
    }
  }
  frame.addEventListener('load', watch)
  return () => frame.removeEventListener('load', watch)
}
