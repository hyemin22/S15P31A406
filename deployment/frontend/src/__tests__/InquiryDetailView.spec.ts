// 문의 상세(INQ-03 화면, S15P31A406-434 · 490 · 491 · 497): 사람마다 답 · 닫기 · 고치기 · 처리를 보이는지, 첨부 내려받기 · 올리기와 각 API 호출을 봅니다.
const session = vi.hoisted(() => ({ info: { value: { memberId: '1', roles: ['DEVELOPER'] } } }))

vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: session.info,
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'

import type { InquiryDetail } from '../api/inquiry'
import { formatDateTime } from '../lib/format'
import router from '../router'
import InquiryDetailView from '../views/InquiryDetailView.vue'
import XDropdown from '../components/x/XDropdown.vue'

function inquiry(overrides: Partial<InquiryDetail> = {}): InquiryDetail {
  return {
    inquiryId: 7,
    category: 'PLATFORM',
    inquiryType: 'DEV_DEPLOY',
    title: '확인용 배포가 반복 실패',
    status: 'RECEIVED',
    source: 'MCP',
    project: { projectId: 3, name: '채용 현황' },
    author: { memberId: 1, name: '홍길동', employeeNo: '1546285', department: '회계팀' },
    replyCount: 2,
    lastRepliedAt: '2026-11-03T11:00:00+09:00',
    createdAt: '2026-11-03T10:00:00+09:00',
    updatedAt: '2026-11-03T11:00:00+09:00',
    content: '하려던 작업: 다시 배포',
    errorCode: 'ERR-COMMON-07',
    errorMessage: '환경 변수 목록을 읽지 못했습니다',
    closedAt: null,
    editedAt: null,
    attachments: [],
    portalUrl: 'https://localhost:5173/inquiries/7',
    replies: [
      {
        replyId: 1,
        author: {
          memberId: 9,
          name: '관리자',
          employeeNo: '1000001',
          department: null,
          admin: true,
        },
        content: '배포 시각을 알려 주세요.',
        system: false,
        createdAt: '2026-11-03T11:00:00+09:00',
        attachments: [],
      },
      {
        replyId: 2,
        author: {
          memberId: 9,
          name: '관리자',
          employeeNo: '1000001',
          department: null,
          admin: true,
        },
        content: '상태를 추가 정보 요청(으)로 바꿨습니다.',
        system: true,
        createdAt: '2026-11-03T11:05:00+09:00',
        attachments: [],
      },
      {
        replyId: 3,
        author: {
          memberId: 9,
          name: '관리자',
          employeeNo: '1000001',
          department: null,
          admin: true,
        },
        content: '이번 주 안에 고치겠습니다.',
        system: false,
        createdAt: '2026-11-03T11:10:00+09:00',
        attachments: [],
      },
    ],
    ...overrides,
  }
}

const fetchMock = vi.fn<typeof fetch>()

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** 조회는 [current]를, 쓰기는 [after]를 돌려줍니다. */
function stubApi(current: InquiryDetail | null, after: InquiryDetail = inquiry()) {
  fetchMock.mockImplementation(async (_input, init) => {
    if (!init?.method || init.method === 'GET') {
      return current
        ? json(200, { data: current })
        : json(404, { error: { code: 'ERR-INQ-01', message: '요청한 문의를 찾을 수 없습니다.' } })
    }
    return json(200, { data: after })
  })
  vi.stubGlobal('fetch', fetchMock)
}

function writeCall(): [string, RequestInit] | undefined {
  const call = fetchMock.mock.calls.find(([, init]) => init?.method && init.method !== 'GET')
  return call ? [String(call[0]), call[1] as RequestInit] : undefined
}

async function mountDetail(memberId = '1', roles = ['DEVELOPER']) {
  session.info.value = { memberId, roles }
  await router.push('/inquiries/7')
  const wrapper = mount(InquiryDetailView, {
    props: { inquiryId: 7 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

/** 항목형 표의 [항목 이름, 값] 목록 */
function items(form: ReturnType<Awaited<ReturnType<typeof mountDetail>>['find']>) {
  return form
    .findAll('.x-form-item')
    .map((item) => [
      item.find('.x-form-item__label').text(),
      item.find('.x-form-item__content').text(),
    ])
}

function button(wrapper: Awaited<ReturnType<typeof mountDetail>>, text: string) {
  return wrapper.findAll('button').find((item) => item.text() === text)
}

enableAutoUnmount(afterEach)

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('InquiryDetailView', () => {
  it('정보 · 내용 · 답과 변경 기록을 보여 주고, 다른 사용자는 읽기만 한다', async () => {
    stubApi(inquiry())
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('#7')
    expect(wrapper.text()).toContain('배포 플랫폼 · 확인용 배포')
    expect(wrapper.text()).toContain('AI 도구')
    expect(wrapper.text()).toContain('ERR-COMMON-07')
    expect(wrapper.text()).toContain('하려던 작업: 다시 배포')
    expect(wrapper.text()).toContain('답변 (2건)')
    const replies = wrapper.find('.inquiry-detail__replies')
    const forms = replies.findAll('form.x-form')
    expect(forms).toHaveLength(2)
    expect(forms[0]!.classes()).toContain('inquiry-detail__info')
    expect(items(forms[0]!)).toEqual([
      ['작성자', '관리자(1000001)관리자'],
      ['작성 시각', formatDateTime('2026-11-03T11:00:00+09:00')],
      ['내용', '배포 시각을 알려 주세요.'],
    ])
    expect(forms[0]!.find('.x-badge').text()).toBe('관리자')
    expect(items(forms[1]!)[2]).toEqual(['내용', '이번 주 안에 고치겠습니다.'])
    // 변경 기록은 표가 아니라 두 답 사이의 한 줄 안내로, 시간순 자리에 둡니다.
    expect(replies.element.children[1]!.matches('.inquiry-detail__system')).toBe(true)
    const system = replies.find('.inquiry-detail__system')
    expect(system.find('.x-icon').exists()).toBe(true)
    expect(system.text()).toBe(
      `관리자 · 상태를 추가 정보 요청(으)로 바꿨습니다.${formatDateTime('2026-11-03T11:05:00+09:00')}`,
    )
    expect(system.find('form').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('아직 답이 없습니다.')
    expect(wrapper.text()).toContain('작성자와 관리자만 답할 수 있습니다.')
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(button(wrapper, '문의 닫기')).toBeUndefined()
    expect(wrapper.text()).not.toContain('글 고치기')
  })

  it('작성자와 답한 사람을 「이름(사번) / 부서」로 보여 주고, 고친 글에는 수정됨을 붙인다', async () => {
    stubApi(inquiry({ editedAt: '2026-11-03T12:00:00+09:00' }))
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('홍길동(1546285) / 회계팀')
    expect(wrapper.find('.inquiry-detail__replies .x-form-item__content').text()).toContain(
      '관리자(1000001)',
    )
    expect(wrapper.text()).toContain('수정됨')
  })

  it('작성자는 답을 달고 확인 창을 거쳐 문의를 닫는다', async () => {
    stubApi(inquiry({ status: 'NEED_INFO' }), inquiry({ status: 'IN_PROGRESS' }))
    const wrapper = await mountDetail('1')

    const editLink = wrapper.findAll('a').find((item) => item.text() === '글 고치기')
    expect(editLink?.attributes('href')).toBe('/inquiries/7/edit')
    expect(wrapper.text()).not.toContain('수정됨')

    await wrapper.get('textarea').setValue('  오후 3시에 배포했습니다.  ')
    await button(wrapper, '답 달기')!.trigger('click')
    await flushPromises()
    const [url, init] = writeCall()!
    expect(url).toBe('/api/v1/inquiries/7/replies')
    expect(JSON.parse(String(init.body))).toEqual({ content: '오후 3시에 배포했습니다.' })

    fetchMock.mockClear()
    await button(wrapper, '문의 닫기')!.trigger('click')
    await flushPromises()
    const confirm = Array.from(document.body.querySelectorAll('button')).find(
      (item) => item.textContent?.trim() === '닫기',
    )
    confirm!.click()
    await flushPromises()
    expect(writeCall()![0]).toBe('/api/v1/inquiries/7/close')
  })

  it('관리자는 상태 · 답을 한 번에 저장하고, 추가 정보 요청 · 답변 완료는 답 없이 보내지 않는다', async () => {
    stubApi(inquiry())
    const wrapper = await mountDetail('9', ['ADMIN'])
    const status = wrapper
      .findAllComponents(XDropdown)
      .find((item) => item.find('[aria-label="상태 바꾸기"]').exists())!

    status.vm.$emit('update:modelValue', 'ANSWERED')
    await flushPromises()
    await button(wrapper, '저장')!.trigger('click')
    await flushPromises()
    expect(writeCall()).toBeUndefined()
    expect(wrapper.text()).toContain('답변 완료(으)로 바꾸려면 답을 함께 써 주세요.')

    await wrapper.get('textarea').setValue('권한을 고쳤습니다.')
    await button(wrapper, '저장')!.trigger('click')
    await flushPromises()
    const [url, init] = writeCall()!
    expect(url).toBe('/api/v1/admin/inquiries/7')
    expect(init.method).toBe('PATCH')
    expect(JSON.parse(String(init.body))).toEqual({
      status: 'ANSWERED',
      reply: '권한을 고쳤습니다.',
    })
  })

  it('종료된 문의는 답 쓰기 대신 새 문의 쓰기를 안내한다', async () => {
    stubApi(inquiry({ status: 'CLOSED', closedAt: '2026-11-03T12:00:00+09:00' }))
    const wrapper = await mountDetail('1')

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.find('.section-card .notice-box').exists()).toBe(false)
    expect(wrapper.find('.notice-box').text()).toContain('종료된 문의입니다.')
    expect(wrapper.find('.notice-box a').attributes('href')).toBe('/inquiries/new')
    expect(wrapper.text()).not.toContain('작성자와 관리자만 답할 수 있습니다.')
    expect(button(wrapper, '문의 닫기')).toBeUndefined()
  })

  it('답이 없으면 빈 목록 문구를 보여 준다', async () => {
    stubApi(inquiry({ replyCount: 0, replies: [] }))
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('답변 (0건)')
    expect(wrapper.find('.inquiry-detail__replies').exists()).toBe(false)
    expect(wrapper.text()).toContain('아직 답이 없습니다.')
  })

  it('글 · 답의 첨부를 보여 주고, 이름을 누르면 인증 헤더를 붙여 내려받는다', async () => {
    const attachment = {
      attachmentId: 5,
      fileName: '화면.png',
      contentType: 'image/png',
      sizeBytes: 2048,
      createdAt: '2026-11-03T10:00:00+09:00',
    }
    const base = inquiry()
    stubApi(
      inquiry({
        attachments: [attachment],
        replies: [
          {
            ...base.replies[0]!,
            attachments: [{ ...attachment, attachmentId: 6, fileName: '답.pdf' }],
          },
        ],
      }),
    )
    // jsdom에는 파일 주소 만들기가 없어 내려받기 저장만 흉내 냅니다.
    Object.assign(URL, { createObjectURL: () => 'blob:x', revokeObjectURL: () => {} })
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('화면.png')
    expect(wrapper.text()).toContain('2 KB')
    expect(wrapper.find('.inquiry-detail__replies').text()).toContain('답.pdf')
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '화면.png')!
      .trigger('click')
    await flushPromises()

    const call = fetchMock.mock.calls.find(([url]) => String(url).includes('/attachments/5'))!
    expect(String(call[0])).toBe('/api/v1/inquiries/7/attachments/5')
    expect(new Headers(call[1]?.headers).get('Authorization')).toBe('Bearer test-access-token')
  })

  it('답에 첨부를 고르면 답을 단 뒤 내가 단 그 답에 올린다', async () => {
    const base = inquiry()
    const mine = {
      ...base.replies[0]!,
      replyId: 3,
      author: { memberId: 1, name: '홍길동', employeeNo: null, department: null, admin: false },
      content: '오후 3시에 배포했습니다.',
    }
    stubApi(inquiry({ status: 'NEED_INFO' }), inquiry({ replies: [...base.replies, mine] }))
    const wrapper = await mountDetail('1')

    await wrapper.get('textarea').setValue('오후 3시에 배포했습니다.')
    const picker = wrapper.get('.x-file-uploader input[type="file"]')
    Object.defineProperty(picker.element, 'files', { value: [new File(['png'], '배포.png')] })
    await picker.trigger('change')
    await button(wrapper, '답 달기')!.trigger('click')
    await flushPromises()

    const upload = fetchMock.mock.calls.find(([url]) => String(url).includes('/attachments'))!
    expect(String(upload[0])).toBe('/api/v1/inquiries/7/attachments?replyId=3')
    expect(((upload[1]!.body as FormData).get('file') as File).name).toBe('배포.png')
  })

  it('첨부만 있고 답이 없으면 보내지 않는다', async () => {
    stubApi(inquiry())
    const wrapper = await mountDetail('1')

    const picker = wrapper.get('.x-file-uploader input[type="file"]')
    Object.defineProperty(picker.element, 'files', { value: [new File(['png'], '배포.png')] })
    await picker.trigger('change')
    await button(wrapper, '답 달기')!.trigger('click')
    await flushPromises()

    expect(writeCall()).toBeUndefined()
    expect(wrapper.text()).toContain('첨부를 올리려면 답을 함께 써 주세요.')
  })

  it('긴 앱 이름 · 오류 메시지 · 내용은 칸 안에서 줄을 바꾸도록 표시한다', async () => {
    stubApi(inquiry())
    const wrapper = await mountDetail('5')

    // 좁은 화면에서 페이지 전체가 가로로 스크롤되지 않게 합니다(줄바꿈 계산은 화면 측정으로 확인).
    expect(wrapper.find('a.inquiry-detail__project').text()).toBe('채용 현황')
    expect(wrapper.find('.hp-break').text()).toBe('환경 변수 목록을 읽지 못했습니다')
  })

  it('없거나 볼 수 없는 문의는 찾을 수 없다고 알린다', async () => {
    stubApi(null)
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('문의를 찾을 수 없습니다.')
  })
})
