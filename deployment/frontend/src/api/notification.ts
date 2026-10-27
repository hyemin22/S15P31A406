// 내 알림(NOTI-01~03). 알림은 운영 관리 백엔드가 가지고, 포털 주소의 /api/v1/notifications를
// Gateway(운영)와 개발 서버 프록시(로컬)가 운영 관리 백엔드로 넘깁니다(S15P31A406-266).
// 운영 관리가 응답하지 않을 수 있으므로 업무 API와 달리 401을 받아도 포털 로그인을 끊지 않습니다.
import { getSession } from '@/auth/runtime'
import { ApiError } from './http'

export interface NotificationItem {
  notificationId: number
  title: string
  content: string
  /** 알림을 만든 화면 안의 경로. 운영 관리 알림은 운영 관리 경로(예: '/services/12')입니다. */
  url: string | null
  createdAt: string | null
  /** 읽은 일시. 읽지 않았으면 null */
  checkedAt: string | null
}

export interface NotificationPage {
  data: NotificationItem[]
  page: number
  totalCount: number
  /** 필터와 상관없이 읽지 않은 알림 수(헤더 배지) */
  unreadCount: number
}

const BASE_URL = '/api/v1/notifications'

async function send(path: string, init: RequestInit = {}): Promise<Response> {
  const session = getSession()
  await session.ensure()
  const token = session.getAccessToken()
  if (!token) throw new ApiError(401, 'ERR-AUTH-03', '다시 로그인해 주세요.')
  let response: Response
  try {
    response = await fetch(`${BASE_URL}${path}`, {
      ...init,
      headers: { Accept: 'application/json', Authorization: `Bearer ${token}` },
      credentials: 'omit',
      cache: 'no-store',
      signal: AbortSignal.timeout(12000),
    })
  } catch {
    throw new ApiError(0, 'ERR-NETWORK', '알림 서버에 연결하지 못했습니다.')
  }
  if (!response.ok) {
    const body = (await response.json().catch(() => ({}))) as {
      error?: { code?: string; message?: string }
    }
    throw new ApiError(
      response.status,
      body.error?.code ?? 'ERR-UNKNOWN',
      body.error?.message ?? '알림을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    )
  }
  return response
}

/** NOTI-01 내 알림 목록. 응답 모양이 다르면(운영 관리가 아닌 서버가 답한 경우) 실패로 봅니다. */
export async function getNotifications(params: {
  unreadOnly: boolean
  page: number
  size: number
}): Promise<NotificationPage> {
  const query = new URLSearchParams({
    unreadOnly: String(params.unreadOnly),
    page: String(params.page),
    size: String(params.size),
  })
  const response = await send(`?${query}`)
  const body = (await response.json().catch(() => null)) as Partial<NotificationPage> | null
  if (!body || !Array.isArray(body.data) || typeof body.unreadCount !== 'number') {
    throw new ApiError(502, 'ERR-UNKNOWN', '알림 응답을 확인할 수 없습니다.')
  }
  return body as NotificationPage
}

/** NOTI-02 알림 읽음 처리 */
export async function markNotificationRead(notificationId: number): Promise<void> {
  await send(`/${notificationId}/read`, { method: 'PATCH' })
}

/** NOTI-03 알림 전체 읽음 */
export async function markAllNotificationsRead(): Promise<void> {
  await send('/read-all', { method: 'PATCH' })
}
