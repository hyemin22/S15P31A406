import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import NotificationSendView from '@/views/NotificationSendView.vue'
import { ApiError } from '@/api/client'
import type * as memberApi from '@/api/member'
import { searchMembers, type MemberSearchItem } from '@/api/member'
import type * as notificationApi from '@/api/notification'
import { sendNotification } from '@/api/notification'

// 관리자 알림 보내기(NOTI-05). 회원 검색(OPS-13)과 발송 API를 가짜로 바꿔 화면 동작만 봅니다.

vi.mock('@/api/notification', async (importOriginal) => ({
  ...(await importOriginal<typeof notificationApi>()),
  sendNotification: vi.fn<typeof notificationApi.sendNotification>(),
}))
vi.mock('@/api/member', () => ({
  searchMembers: vi.fn<typeof memberApi.searchMembers>(),
}))

const KIM: MemberSearchItem = {
  memberId: 21,
  name: '테스트회원A',
  email: 'member-a@example.invalid',
  employeeNo: 'TEST-001',
  department: '합성 부서',
}
const LEE: MemberSearchItem = {
  memberId: 22,
  name: '테스트회원B',
  email: 'member-b@example.invalid',
  employeeNo: null,
  department: null,
}

async function mountView() {
  const wrapper = mount(NotificationSendView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 문서 전체에서 찾습니다. */
function buttonInBody(text: string): DOMWrapper<HTMLElement> {
  const button = [...document.body.querySelectorAll<HTMLElement>('button')].find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) throw new Error(`${text} 버튼이 없습니다.`)
  return new DOMWrapper(button)
}

/** 확인 창 안의 버튼. 폼 아래에도 같은 글자의 「보내기」가 있어 창 안에서만 찾습니다. */
function dialogButton(text: string): DOMWrapper<HTMLElement> {
  const button = [
    ...document.body.querySelectorAll<HTMLElement>(
      '[role="dialog"] button, [role="alertdialog"] button',
    ),
  ].find((element) => element.textContent?.trim() === text)
  if (!button) throw new Error(`창 안에 ${text} 버튼이 없습니다.`)
  return new DOMWrapper(button)
}

function choice(type: 'radio' | 'checkbox', text: string): DOMWrapper<HTMLInputElement> {
  const input = [...document.body.querySelectorAll<HTMLInputElement>(`input[type="${type}"]`)].find(
    (element) => element.closest('label')?.textContent?.trim() === text,
  )
  if (!input) throw new Error(`${text} ${type}가 없습니다.`)
  return new DOMWrapper(input)
}

function inBody(selector: string): DOMWrapper<HTMLElement> {
  const element = document.body.querySelector<HTMLElement>(selector)
  if (!element) throw new Error(`${selector}가 없습니다.`)
  return new DOMWrapper(element)
}

async function fill(
  wrapper: Awaited<ReturnType<typeof mountView>>,
  title: string,
  content: string,
) {
  await wrapper.get('input[name="title"]').setValue(title)
  await wrapper.get('textarea[name="content"]').setValue(content)
}

/** 회원 추가 창을 열어 검색하고, 고른 회원들을 더합니다. */
async function addMembers(found: MemberSearchItem[], pick: MemberSearchItem[]) {
  vi.mocked(searchMembers).mockResolvedValueOnce(found)
  await buttonInBody('회원 추가').trigger('click')
  await flushPromises()
  await new DOMWrapper(inBody('#member-keyword').element).setValue('테스트')
  await buttonInBody('검색').trigger('click')
  await flushPromises()
  for (const member of pick) {
    const item = [...document.body.querySelectorAll<HTMLElement>('.member-list__item')].find(
      (element) => element.textContent?.includes(member.email),
    )
    if (!item) throw new Error(`${member.name} 후보가 없습니다.`)
    item.click()
    await flushPromises()
  }
  await buttonInBody(`${pick.length}명 추가`).trigger('click')
  await flushPromises()
}

async function submit(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await wrapper.get('form#notification-send-form').trigger('submit')
  await flushPromises()
}

function confirmOpen(): boolean {
  return document.body.querySelector('[data-testid="confirm-title"]') !== null
}

enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.mocked(sendNotification).mockResolvedValue({
    recipientCount: 2,
    channels: [{ channel: 'PLATFORM', status: 'SENT', sentCount: 2, failedCount: 0, detail: null }],
  })
})
afterEach(() => {
  vi.mocked(sendNotification).mockReset()
  vi.mocked(searchMembers).mockReset()
})

describe('NotificationSendView', () => {
  it('제목 · 내용 · 받는 회원이 없으면 보내지 않고 칸마다 알려 준다', async () => {
    const wrapper = await mountView()

    expect(wrapper.find('h2').text()).toBe('알림 보내기')
    // 기본은 회원 선택 · 플랫폼 알림만입니다.
    expect(choice('radio', '회원 선택').element.checked).toBe(true)
    expect(choice('checkbox', '플랫폼 알림(알림함)').element.checked).toBe(true)
    expect(choice('checkbox', 'Teams 운영 채널').element.checked).toBe(false)

    await submit(wrapper)

    expect(confirmOpen()).toBe(false)
    expect(sendNotification).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('받는 회원을 한 명 이상 고르세요.')
    expect(wrapper.get('input[name="title"]').attributes('aria-invalid')).toBe('true')
    expect(wrapper.get('textarea[name="content"]').attributes('aria-invalid')).toBe('true')
    expect(wrapper.text()).toContain('표시한 항목을 고쳐 주세요.')
  })

  it('채널을 모두 끄거나 연결 주소가 틀리면 보내지 않는다', async () => {
    const wrapper = await mountView()
    await choice('radio', '전체 회원').setValue(true)
    await fill(wrapper, '점검 안내', '오늘 18시에 점검합니다.')
    await choice('checkbox', '플랫폼 알림(알림함)').setValue(false)
    await wrapper.get('input[name="url"]').setValue('javascript:alert(1)')

    await submit(wrapper)

    expect(confirmOpen()).toBe(false)
    expect(wrapper.text()).toContain('채널을 하나 이상 고르세요.')
    expect(wrapper.get('input[name="url"]').attributes('aria-invalid')).toBe('true')
  })

  it('검색한 회원을 여러 명 골라 칩으로 보여 주고 뺄 수 있다', async () => {
    const wrapper = await mountView()

    await addMembers([KIM, LEE], [KIM, LEE])

    const chips = wrapper.findAll('.x-chip')
    expect(chips.map((chip) => chip.text())).toEqual([
      '테스트회원A(TEST-001) / 합성 부서',
      '테스트회원B',
    ])
    expect(wrapper.text()).toContain('2명 · 한 번에 최대 100명까지 고릅니다.')

    await chips[0]!.get('.x-chip__remove').trigger('click')
    expect(wrapper.findAll('.x-chip').map((chip) => chip.text())).toEqual(['테스트회원B'])

    // 이미 고른 회원은 다시 고를 수 없습니다.
    vi.mocked(searchMembers).mockResolvedValueOnce([KIM, LEE])
    await buttonInBody('회원 추가').trigger('click')
    await flushPromises()
    await new DOMWrapper(inBody('#member-keyword').element).setValue('테스트')
    await buttonInBody('검색').trigger('click')
    await flushPromises()
    const items = [...document.body.querySelectorAll<HTMLButtonElement>('.member-list__item')]
    expect(items.map((item) => [item.textContent?.includes('추가됨'), item.disabled])).toEqual([
      [false, false],
      [true, true],
    ])
  })

  it('확인 창에 받는 사람 · 채널 · 제목을 보여 주고, 보내면 고른 값을 요청 본문에 담는다', async () => {
    const wrapper = await mountView()
    await addMembers([KIM, LEE], [KIM, LEE])
    await choice('checkbox', 'Outlook 메일').setValue(true)
    await choice('checkbox', 'Teams 운영 채널').setValue(true)
    await fill(wrapper, '  점검 안내  ', '오늘 18시에\n점검합니다.')
    await wrapper.get('input[name="url"]').setValue('/apps/12')

    await submit(wrapper)

    expect(inBody('[data-testid="confirm-recipients"]').text()).toBe('회원 2명')
    expect(inBody('[data-testid="confirm-channels"]').text()).toBe('플랫폼 알림 · Teams · Outlook')
    expect(inBody('[data-testid="confirm-title"]').text()).toBe('점검 안내')
    expect(sendNotification).not.toHaveBeenCalled()

    await dialogButton('보내기').trigger('click')
    await flushPromises()

    expect(sendNotification).toHaveBeenCalledWith({
      target: 'MEMBERS',
      memberIds: [21, 22],
      channels: ['PLATFORM', 'TEAMS', 'OUTLOOK'],
      title: '점검 안내',
      content: '오늘 18시에\n점검합니다.',
      url: '/apps/12',
    })
  })

  it('전체 회원이면 회원 ID 없이 보내고, 확인 창에서 취소하면 보내지 않는다', async () => {
    const wrapper = await mountView()
    await choice('radio', '전체 회원').setValue(true)
    await fill(wrapper, '점검 안내', '내용')

    await submit(wrapper)
    expect(inBody('[data-testid="confirm-recipients"]').text()).toBe('전체 회원')
    await dialogButton('취소').trigger('click')
    await flushPromises()
    expect(sendNotification).not.toHaveBeenCalled()

    await submit(wrapper)
    await dialogButton('보내기').trigger('click')
    await flushPromises()
    expect(sendNotification).toHaveBeenCalledWith(
      expect.objectContaining({ target: 'ALL', memberIds: [], channels: ['PLATFORM'], url: null }),
    )
  })

  it('보낸 뒤 화면 위쪽에 채널별 결과를 알리고 입력을 비운다', async () => {
    vi.mocked(sendNotification).mockResolvedValue({
      recipientCount: 120,
      channels: [
        { channel: 'PLATFORM', status: 'SENT', sentCount: 120, failedCount: 0, detail: null },
        { channel: 'TEAMS', status: 'DISABLED', sentCount: 0, failedCount: 0, detail: null },
        {
          channel: 'OUTLOOK',
          status: 'QUEUED',
          sentCount: 118,
          failedCount: 2,
          detail: '메일 주소가 없는 회원 2명',
        },
      ],
    })
    const wrapper = await mountView()
    await choice('radio', '전체 회원').setValue(true)
    await fill(wrapper, '점검 안내', '내용')
    await submit(wrapper)
    await dialogButton('보내기').trigger('click')
    await flushPromises()

    expect(confirmOpen()).toBe(false)
    const result = wrapper.get('[data-testid="send-result"]')
    expect(result.attributes('role')).toBe('status')
    expect(result.text()).toContain('받는 사람 120명에게 알림을 보냈습니다.')
    const rows = result.findAll('.send-result__item').map((row) => row.text())
    expect(rows).toEqual([
      '플랫폼 알림보냄120명의 알림함에 남겼습니다.',
      'Teams설정 안 됨연동 설정(webhook URL)이 없어 보내지 않았습니다.',
      'Outlook보내는 중118명에게 메일을 보냅니다. 2명 실패 (메일 주소가 없는 회원 2명)',
    ])
    // 설정 안 됨 · 실패가 있으면 주의 색으로 알립니다.
    expect(result.classes()).toContain('send-notice--warning')
    expect((wrapper.get('input[name="title"]').element as HTMLInputElement).value).toBe('')
  })

  it('서버가 회원 · 칸 오류를 알려 주면 그 칸에 보여 주고 확인 창을 닫는다', async () => {
    vi.mocked(sendNotification).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '잘못된 요청입니다.', 'trace-1', [
        { field: 'memberIds', reason: '퇴사한 회원에게는 보낼 수 없습니다: 22' },
        { field: 'title', reason: '200자 이하로 입력하세요.' },
      ]),
    )
    const wrapper = await mountView()
    await addMembers([KIM, LEE], [KIM, LEE])
    await fill(wrapper, '점검 안내', '내용')
    await submit(wrapper)
    await dialogButton('보내기').trigger('click')
    await flushPromises()

    expect(confirmOpen()).toBe(false)
    expect(wrapper.text()).toContain('퇴사한 회원에게는 보낼 수 없습니다: 22')
    expect(wrapper.get('input[name="title"]').attributes('aria-invalid')).toBe('true')
  })

  it('권한이 없으면 확인 창 안에 이유를 보여 준다', async () => {
    vi.mocked(sendNotification).mockRejectedValue(
      new ApiError(403, 'ERR-COMMON-03', '권한이 없습니다.'),
    )
    const wrapper = await mountView()
    await choice('radio', '전체 회원').setValue(true)
    await fill(wrapper, '점검 안내', '내용')
    await submit(wrapper)
    await dialogButton('보내기').trigger('click')
    await flushPromises()

    expect(confirmOpen()).toBe(true)
    expect(document.body.textContent).toContain('관리자만 알림을 보낼 수 있습니다.')
  })
})
