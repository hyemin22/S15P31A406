import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createRouter, createWebHistory } from 'vue-router'
import NotificationView from '@/views/NotificationView.vue'
import { ApiError } from '@/api/client'
import type * as notificationApi from '@/api/notification'
import {
  getNotifications,
  markNotificationRead,
  sendTestNotification,
  type NotificationPage,
} from '@/api/notification'

vi.mock('@/api/notification', () => ({
  getNotifications: vi.fn<typeof notificationApi.getNotifications>(),
  markNotificationRead: vi.fn<typeof notificationApi.markNotificationRead>(),
  markAllNotificationsRead: vi.fn<typeof notificationApi.markAllNotificationsRead>(),
  sendTestNotification: vi.fn<typeof notificationApi.sendTestNotification>(),
}))

const PAGE: NotificationPage = {
  items: [
    {
      notificationId: 2,
      title: '[장애] 매출 대시보드 (PROD)',
      content: '헬스체크 3회 연속 실패',
      url: '/services/12',
      createdAt: '2026-10-20T14:02:11+09:00',
      checkedAt: null,
    },
    {
      notificationId: 1,
      title: '[복구] 매출 대시보드 (PROD)',
      content: '6분 만에 복구',
      url: null,
      createdAt: '2026-10-20T13:50:00+09:00',
      checkedAt: '2026-10-20T13:55:00+09:00',
    },
  ],
  page: 1,
  totalCount: 2,
  unreadCount: 1,
}

async function mountView() {
  const router = createRouter({
    history: createWebHistory(),
    routes: [
      { path: '/notifications', name: 'notifications', component: NotificationView },
      { path: '/services/:projectId', name: 'service-detail', component: NotificationView },
    ],
  })
  await router.push('/notifications')
  await router.isReady()
  const wrapper = mount(NotificationView, { global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

function findButton(wrapper: Awaited<ReturnType<typeof mountView>>['wrapper'], text: string) {
  return wrapper.findAll('button').find((button) => button.text().includes(text))
}

describe('NotificationView', () => {
  beforeEach(() => {
    vi.mocked(getNotifications).mockResolvedValue(PAGE)
    vi.mocked(markNotificationRead).mockResolvedValue()
  })

  it('내 알림을 읽음 여부와 함께 보여준다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('[장애] 매출 대시보드 (PROD)')
    expect(wrapper.text()).toContain('안 읽음')
    expect(wrapper.text()).toContain('10.20 14:02')
    expect(wrapper.text()).toContain('읽지 않은 알림 1개')
  })

  it('읽지 않은 알림을 누르면 읽음 처리하고 링크 화면으로 이동한다', async () => {
    const { wrapper, router } = await mountView()

    await findButton(wrapper, '[장애] 매출 대시보드')?.trigger('click')
    await flushPromises()

    expect(markNotificationRead).toHaveBeenCalledWith(2)
    expect(router.currentRoute.value.path).toBe('/services/12')
  })

  it('배포 포털 화면을 가리키는 알림은 읽음 처리만 하고 이동하지 않는다', async () => {
    const unread = PAGE.items[0]
    if (!unread) throw new Error('표본 알림이 없습니다')
    vi.mocked(getNotifications).mockResolvedValue({
      ...PAGE,
      items: [{ ...unread, title: '「매출 대시보드」 공개 승인', url: '/apps/3' }],
    })
    const { wrapper, router } = await mountView()

    await findButton(wrapper, '공개 승인')?.trigger('click')
    await flushPromises()

    expect(markNotificationRead).toHaveBeenCalledWith(2)
    expect(router.currentRoute.value.path).toBe('/notifications')
  })

  it('지금 화면을 가리키는 알림을 누르면 읽음 처리 후 목록을 다시 불러온다', async () => {
    const unread = PAGE.items[0]
    if (!unread) throw new Error('표본 알림이 없습니다')
    const self = { ...unread, url: '/notifications' }
    vi.mocked(getNotifications)
      .mockResolvedValueOnce({ ...PAGE, items: [self] })
      .mockResolvedValue({
        ...PAGE,
        items: [{ ...self, checkedAt: '2026-10-20T15:00:00+09:00' }],
        unreadCount: 0,
      })
    const { wrapper } = await mountView()

    await findButton(wrapper, '[장애] 매출 대시보드')?.trigger('click')
    await flushPromises()

    expect(markNotificationRead).toHaveBeenCalledWith(2)
    expect(wrapper.text()).not.toContain('안 읽음')
    expect(wrapper.text()).toContain('읽지 않은 알림 0개')
  })

  it('테스트 알림을 보내면 채널별 결과를 한국어로 보여준다', async () => {
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: 3,
      channels: [
        { channel: 'PLATFORM', status: 'SENT', detail: null },
        { channel: 'TEAMS', status: 'DISABLED', detail: null },
        { channel: 'OUTLOOK', status: 'SENT', detail: null },
      ],
    })
    const { wrapper } = await mountView()

    await findButton(wrapper, '전체 알림 보내기')?.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('플랫폼 알림')
    expect(wrapper.text()).toContain('보냄')
    expect(wrapper.text()).toContain('설정 안 됨')
    expect(wrapper.text()).toContain('Outlook')
    expect(wrapper.text()).toContain('연동 설정(webhook URL)이 없어 보내지 않았습니다.')
  })

  it('알림 채널 표는 보내기 전에도 채널을 모두 보여준다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('플랫폼 알림')
    expect(findButton(wrapper, '플랫폼 알림만 보내기')).toBeDefined()
    expect(findButton(wrapper, 'Teams만 보내기')).toBeDefined()
    expect(findButton(wrapper, 'Outlook만 보내기')).toBeDefined()
    expect(wrapper.text()).toContain('보내기 전')
  })

  it('Outlook만 보내면 그 채널 결과만 바꾸고 알림 목록은 다시 불러오지 않는다', async () => {
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: null,
      channels: [{ channel: 'OUTLOOK', status: 'FAILED', detail: 'HTTP 400' }],
    })
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await findButton(wrapper, 'Outlook만 보내기')?.trigger('click')
    await flushPromises()

    expect(sendTestNotification).toHaveBeenLastCalledWith('OUTLOOK')
    expect(wrapper.text()).toContain('HTTP 400')
    expect(wrapper.text()).toContain('보내기 전')
    expect(getNotifications).not.toHaveBeenCalled()
  })

  it('플랫폼 알림만 보내면 새 알림이 생기므로 알림 목록을 다시 불러온다', async () => {
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: 4,
      channels: [{ channel: 'PLATFORM', status: 'SENT', detail: null }],
    })
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await findButton(wrapper, '플랫폼 알림만 보내기')?.trigger('click')
    await flushPromises()

    expect(sendTestNotification).toHaveBeenLastCalledWith('PLATFORM')
    expect(wrapper.text()).toContain('보냄')
    expect(getNotifications).toHaveBeenCalled()
  })

  it('관리자가 아니면 테스트 알림을 보낼 수 없다고 안내한다', async () => {
    vi.mocked(sendTestNotification).mockRejectedValue(
      new ApiError(403, 'ERR-COMMON-03', '요청한 자원에 대한 접근 권한이 없습니다.'),
    )
    const { wrapper } = await mountView()

    await findButton(wrapper, '전체 알림 보내기')?.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('관리자만 테스트 알림을 보낼 수 있습니다.')
  })

  it('목록을 불러오지 못하면 문의 코드와 함께 안내한다', async () => {
    vi.mocked(getNotifications).mockRejectedValue(
      new ApiError(500, 'ERR-COMMON-05', '알 수 없는 오류가 발생했습니다.', 'abc123'),
    )
    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('잠시 후 다시 시도해 주세요. (문의 코드: abc123)')
  })
})
