// 알림(NOTI-*) API. 운영 관리 API 명세서의 "알림 API"가 기준입니다.
import { request, requestNoContent } from '@/api/client'

export interface NotificationItem {
  notificationId: number
  title: string
  content: string
  /** 운영 관리 화면 안의 경로. 예: '/services/12' */
  url: string | null
  createdAt: string | null
  /** 읽은 일시. 읽지 않았으면 null */
  checkedAt: string | null
}

export interface NotificationPage {
  items: NotificationItem[]
  page: number
  totalCount: number
  /** 필터와 상관없이 읽지 않은 알림 수(헤더 배지) */
  unreadCount: number
}

/** 채널 발송 결과. DISABLED는 연동 설정(webhook URL)이 없어 보내지 않은 경우입니다. */
export type ChannelStatus = 'SENT' | 'FAILED' | 'DISABLED'

export interface ChannelResult {
  /** 'PLATFORM'(플랫폼 알림), 'TEAMS', 'OUTLOOK' */
  channel: string
  status: ChannelStatus
  /** 실패 원인 요약. 예: 'HTTP 400' */
  detail: string | null
}

export interface TestNotificationResult {
  notificationId: number | null
  /** 테스트 알림을 받은 회원. 받는 사람을 고르지 않았으면 요청한 관리자 본인입니다. */
  recipient: { memberId: number; name: string }
  channels: ChannelResult[]
}

interface NotificationPageBody {
  data: NotificationItem[]
  page: number
  totalCount: number
  unreadCount: number
}

/** NOTI-01 내 알림 목록 */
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
  const body = await request<NotificationPageBody>(`/api/v1/notifications?${query}`)
  return {
    items: body.data,
    page: body.page,
    totalCount: body.totalCount,
    unreadCount: body.unreadCount,
  }
}

/** NOTI-02 알림 읽음 처리 */
export function markNotificationRead(notificationId: number): Promise<void> {
  return requestNoContent(`/api/v1/notifications/${notificationId}/read`, { method: 'PATCH' })
}

/** NOTI-03 알림 전체 읽음 */
export function markAllNotificationsRead(): Promise<void> {
  return requestNoContent('/api/v1/notifications/read-all', { method: 'PATCH' })
}

/** 테스트 알림을 하나만 골라 보낼 수 있는 채널 */
export type TestChannel = 'PLATFORM' | 'TEAMS' | 'OUTLOOK'

/**
 * NOTI-04 테스트 알림 발송(관리자)
 *
 * @param channel 이 채널에만 보냅니다. Teams·Outlook만 보내면 플랫폼 알림은 남기지 않습니다. 생략하면 플랫폼 알림과 모든 외부 채널
 * @param memberId 받는 회원. 생략하면 나에게 보냅니다. 없는 회원·퇴사자는 400(fields: memberId)입니다.
 */
export async function sendTestNotification(
  channel?: TestChannel,
  memberId?: number,
): Promise<TestNotificationResult> {
  const params = new URLSearchParams()
  if (channel) params.set('channel', channel)
  if (memberId !== undefined) params.set('memberId', String(memberId))
  const query = params.toString() ? `?${params}` : ''
  const body = await request<{ data: TestNotificationResult }>(
    `/api/v1/admin/notifications/test${query}`,
    { method: 'POST' },
  )
  return body.data
}
