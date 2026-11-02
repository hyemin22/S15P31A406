import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createRouter, createWebHistory } from 'vue-router'
import NotificationView from '@/views/NotificationView.vue'
import { ApiError } from '@/api/client'
import type * as memberApi from '@/api/member'
import { searchMembers } from '@/api/member'
import type * as notificationApi from '@/api/notification'
import {
  getNotifications,
  markAllNotificationsRead,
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

vi.mock('@/api/member', () => ({
  searchMembers: vi.fn<typeof memberApi.searchMembers>(),
}))

/** 받는 사람을 고르지 않았을 때 응답의 받는 사람(요청한 관리자 본인)입니다. */
const ME = { memberId: 1, name: '관리자' }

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
  const wrapper = mount(NotificationView, {
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return { wrapper, router }
}

function findButton(wrapper: Awaited<ReturnType<typeof mountView>>['wrapper'], text: string) {
  return wrapper.findAll('button').find((button) => button.text().includes(text))
}

/** 받는 사람 대화상자는 body로 옮겨 그려지므로 문서 전체에서 찾습니다. */
function bodyButton(text: string): HTMLButtonElement | undefined {
  return Array.from(document.querySelectorAll('button')).find(
    (button) => button.textContent?.trim() === text,
  )
}

/** 받는 사람 대화상자를 열고 검색합니다. */
async function searchRecipient(keyword: string) {
  bodyButton('다른 회원 고르기')?.click()
  await flushPromises()
  const input = document.querySelector<HTMLInputElement>('#recipient-keyword')
  if (!input) throw new Error('검색어 입력칸이 없습니다')
  input.value = keyword
  input.dispatchEvent(new Event('input'))
  await flushPromises()
  bodyButton('검색')?.click()
  await flushPromises()
}

/** 대화상자에서 후보를 골라 받는 사람으로 정합니다. */
async function pickRecipient(label: string) {
  Array.from(document.querySelectorAll('button'))
    .find((button) => button.textContent?.includes(label))
    ?.click()
  await flushPromises()
  bodyButton('이 회원에게 보내기로')?.click()
  await flushPromises()
}

enableAutoUnmount(afterEach)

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

  it('필터를 바꾼 뒤 늦게 온 이전 응답은 목록을 덮지 않는다', async () => {
    let resolveFirst: (page: typeof PAGE) => void = () => {}
    vi.mocked(getNotifications).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveFirst = resolve
      }),
    )
    const { wrapper, router } = await mountView()
    const unreadPage = { ...PAGE, items: [PAGE.items[0]!], totalCount: 1 }
    vi.mocked(getNotifications).mockResolvedValueOnce(unreadPage)
    await router.push('/notifications?unreadOnly=true&page=1')
    await flushPromises()

    resolveFirst(PAGE)
    await flushPromises()

    expect(wrapper.text()).toContain('[장애] 매출 대시보드 (PROD)')
    expect(wrapper.text()).not.toContain('[복구] 매출 대시보드 (PROD)')
  })

  it('알림 채널 확인과 함께 한 화면에 보이도록 내 알림을 5개씩 불러온다', async () => {
    await mountView()

    expect(getNotifications).toHaveBeenCalledWith(expect.objectContaining({ page: 1, size: 5 }))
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
      recipient: ME,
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
    // 보낸 결과에는 누구에게 보냈는지 붙입니다.
    expect(wrapper.text()).toContain('보냄 · 관리자')
  })

  it('알림 채널 표는 보내기 전에도 채널을 모두 보여주고, 받는 사람은 나다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('플랫폼 알림')
    expect(findButton(wrapper, '플랫폼 알림만')).toBeDefined()
    expect(findButton(wrapper, 'Teams만')).toBeDefined()
    expect(findButton(wrapper, 'Outlook만')).toBeDefined()
    expect(wrapper.text()).toContain('보내기 전')
    expect(findButton(wrapper, '다른 회원 고르기')).toBeDefined()
    expect(wrapper.text()).not.toContain('이 회원의 알림함·메일로 갑니다')
  })

  it('Outlook만 보내면 그 채널 결과만 바꾸고 알림 목록은 다시 불러오지 않는다', async () => {
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: null,
      recipient: ME,
      channels: [{ channel: 'OUTLOOK', status: 'FAILED', detail: 'HTTP 400' }],
    })
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await findButton(wrapper, 'Outlook만')?.trigger('click')
    await flushPromises()

    expect(sendTestNotification).toHaveBeenLastCalledWith('OUTLOOK', undefined)
    expect(wrapper.text()).toContain('HTTP 400')
    expect(wrapper.text()).toContain('보내기 전')
    expect(getNotifications).not.toHaveBeenCalled()
  })

  it('플랫폼 알림만 보내면 새 알림이 생기므로 알림 목록을 다시 불러온다', async () => {
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: 4,
      recipient: ME,
      channels: [{ channel: 'PLATFORM', status: 'SENT', detail: null }],
    })
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await findButton(wrapper, '플랫폼 알림만')?.trigger('click')
    await flushPromises()

    expect(sendTestNotification).toHaveBeenLastCalledWith('PLATFORM', undefined)
    expect(wrapper.text()).toContain('보냄')
    expect(getNotifications).toHaveBeenCalled()
  })

  it('다른 회원을 찾아 고르면 그 회원에게 보내고, 내 알림 목록은 다시 불러오지 않는다', async () => {
    vi.mocked(searchMembers).mockResolvedValue([
      {
        memberId: 21,
        name: '김현업',
        email: 'e021@example.invalid',
        employeeNo: null,
        department: null,
      },
    ])
    vi.mocked(sendTestNotification).mockResolvedValue({
      notificationId: 5,
      recipient: { memberId: 21, name: '김현업' },
      channels: [{ channel: 'PLATFORM', status: 'SENT', detail: null }],
    })
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await searchRecipient('김현')
    expect(searchMembers).toHaveBeenCalledWith('김현')
    // 후보를 고르기 전에는 정할 수 없습니다.
    expect(bodyButton('이 회원에게 보내기로')?.disabled).toBe(true)
    await pickRecipient('김현업 · e021@example.invalid')

    // 대화상자가 닫히고, 받는 사람 줄에 고른 회원과 안내가 보입니다.
    expect(document.querySelector('[aria-label="받는 사람 후보"]')).toBeNull()
    expect(wrapper.text()).toContain('김현업 · e021@example.invalid')
    expect(wrapper.text()).toContain('이 회원의 알림함·메일로 갑니다')
    expect(findButton(wrapper, '바꾸기')).toBeDefined()

    await findButton(wrapper, '플랫폼 알림만')?.trigger('click')
    await flushPromises()
    expect(sendTestNotification).toHaveBeenLastCalledWith('PLATFORM', 21)
    expect(wrapper.text()).toContain('보냄 · 김현업')
    expect(getNotifications).not.toHaveBeenCalled()

    // ✕로 나에게 되돌리면 다시 받는 사람 없이 보냅니다.
    await wrapper.find('[aria-label="받는 사람을 나로 되돌리기"]').trigger('click')
    expect(wrapper.text()).not.toContain('이 회원의 알림함·메일로 갑니다')
    await findButton(wrapper, '전체 알림 보내기')?.trigger('click')
    await flushPromises()
    expect(sendTestNotification).toHaveBeenLastCalledWith(undefined, undefined)
  })

  it('보낼 수 없는 회원(퇴사자 등)이면 그 이유를 보여준다', async () => {
    vi.mocked(searchMembers).mockResolvedValue([
      {
        memberId: 22,
        name: '이퇴사',
        email: 'e022@example.invalid',
        employeeNo: null,
        department: null,
      },
    ])
    vi.mocked(sendTestNotification).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '요청 값이 올바르지 않습니다.', null, [
        { field: 'memberId', reason: '퇴사한 회원에게는 보낼 수 없습니다.' },
      ]),
    )
    const { wrapper } = await mountView()

    await searchRecipient('이퇴')
    await pickRecipient('이퇴사 · e022@example.invalid')
    await findButton(wrapper, '전체 알림 보내기')?.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain(
      '이퇴사에게 보낼 수 없습니다. 퇴사한 회원에게는 보낼 수 없습니다.',
    )
  })

  it('내 프로필의 별도 사번 없이 받는 사람을 나로 표시한다', async () => {
    const { wrapper } = await mountView()
    expect(wrapper.get('.recipient-bar__chip').text()).toBe('나')
  })

  it('검색어 없이 찾으면 입력하라고 안내한다', async () => {
    vi.mocked(searchMembers).mockClear()
    await mountView()

    await searchRecipient('  ')

    expect(document.body.textContent).toContain('이름·사번·부서·이메일을 입력하세요.')
    expect(searchMembers).not.toHaveBeenCalled()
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

  it('모두 읽음이 실패하면 목록을 다시 불러와도 오류를 남긴다', async () => {
    vi.mocked(markAllNotificationsRead).mockRejectedValueOnce(
      new ApiError(502, 'ERR-COMMON-07', '외부 연동에 실패했습니다.', 'trace-2'),
    )
    const { wrapper } = await mountView()
    vi.mocked(getNotifications).mockClear()

    await findButton(wrapper, '모두 읽음')?.trigger('click')
    await flushPromises()

    // 실패해도 목록은 다시 불러오고(읽은 것이 있을 수 있음), 그 뒤에도 오류를 남깁니다.
    expect(getNotifications).toHaveBeenCalled()
    expect(wrapper.find('[role="alert"]').text()).toBe(
      '잠시 후 다시 시도해 주세요. (문의 코드: trace-2)',
    )
  })

  it('목록을 불러오지 못하면 문의 코드와 함께 안내한다', async () => {
    vi.mocked(getNotifications).mockRejectedValue(
      new ApiError(500, 'ERR-COMMON-05', '알 수 없는 오류가 발생했습니다.', 'abc123'),
    )
    const { wrapper } = await mountView()

    expect(wrapper.text()).toContain('잠시 후 다시 시도해 주세요. (문의 코드: abc123)')
  })
})
