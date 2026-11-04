// 알림(NOTI-*) API. 운영 관리 API 명세서의 "알림 API"가 기준입니다.
// 내 알림 화면은 배포 포털에 있고, 운영 관리는 헤더 배지용 목록(NOTI-01)과 관리자 알림 발송(NOTI-05)만 부릅니다.
import { request } from '@/api/client'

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

/** 알림 채널. PLATFORM은 플랫폼 알림(받는 사람의 알림함)입니다. */
export type NotificationChannel = 'PLATFORM' | 'TEAMS' | 'OUTLOOK'

/** 받는 사람 범위. ALL은 퇴사자를 뺀 전체 회원, MEMBERS는 memberIds로 고른 회원입니다. */
export type NotificationTarget = 'ALL' | 'MEMBERS'

// 서버(SendNotificationRequest)와 같은 제한
export const SEND_TITLE_MAX_LENGTH = 200
export const SEND_CONTENT_MAX_LENGTH = 2000
export const SEND_URL_MAX_LENGTH = 255
export const SEND_MAX_MEMBERS = 100

export interface SendNotificationBody {
  target: NotificationTarget
  /** MEMBERS일 때 받는 회원 ID(최대 100명). ALL이면 빈 배열 */
  memberIds: number[]
  /** 하나 이상 */
  channels: NotificationChannel[]
  title: string
  content: string
  /** 배포 포털 화면 안의 경로('/apps/12')나 https:// 주소. 없으면 null */
  url: string | null
}

/**
 * 채널 결과. SENT는 플랫폼 알림을 남김, QUEUED는 Teams·Outlook으로 보내도록 맡김(실패하면 서버가 1분 간격 3회 재시도),
 * FAILED는 보낼 수 있는 받는 사람이 없음(Outlook: 모두 메일 주소가 없음), DISABLED는 연동 설정(webhook URL)이 없음입니다.
 */
export type SendStatus = 'SENT' | 'QUEUED' | 'FAILED' | 'DISABLED'

export interface SendChannelResult {
  channel: NotificationChannel
  status: SendStatus
  /** 플랫폼 알림은 남긴 수, Teams는 게시 1건, Outlook은 메일을 맡긴 받는 사람 수 */
  sentCount: number
  /** 보내지 못한 수(Outlook: 메일 주소가 없는 회원) */
  failedCount: number
  /** 설명. 예: '메일 주소가 없는 회원 2명' */
  detail: string | null
}

export interface SendNotificationResult {
  /** 실제로 받는 회원 수 */
  recipientCount: number
  channels: SendChannelResult[]
}

/**
 * NOTI-05 관리자 알림 발송. 없는 회원·퇴사자가 섞이거나 입력이 틀리면 400(fields: memberIds · channels · title · content · url)입니다.
 */
export async function sendNotification(
  body: SendNotificationBody,
): Promise<SendNotificationResult> {
  return (
    await request<{ data: SendNotificationResult }>('/api/v1/admin/notifications', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  ).data
}
