// 문의 상세(INQ-03 화면, S15P31A406-434 · 490): 사람마다 답 · 닫기 · 고치기 · 처리를 보이는지와 각 API 호출을 봅니다.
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
    replyCount: 1,
    lastRepliedAt: '2026-11-03T11:00:00+09:00',
    createdAt: '2026-11-03T10:00:00+09:00',
    updatedAt: '2026-11-03T11:00:00+09:00',
    content: '하려던 작업: 다시 배포',
    errorCode: 'ERR-COMMON-07',
    errorMessage: '환경 변수 목록을 읽지 못했습니다',
    closedAt: null,
    editedAt: null,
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
        createdAt: '2026-11-03T11:00:00+09:00',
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
    expect(wrapper.text()).toContain('답변 (1건)')
    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.findAll('td').map((cell) => cell.text())).toEqual([
      '관리자(1000001)관리자',
      '배포 시각을 알려 주세요.',
      formatDateTime('2026-11-03T11:00:00+09:00'),
    ])
    expect(rows[1]!.findAll('td')[0]!.text()).toBe('관리자')
    expect(rows[1]!.find('.inquiry-detail__system').text()).toBe(
      '상태를 추가 정보 요청(으)로 바꿨습니다.',
    )
    expect(wrapper.text()).toContain('작성자와 관리자만 답할 수 있습니다.')
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(button(wrapper, '문의 닫기')).toBeUndefined()
    expect(wrapper.text()).not.toContain('글 고치기')
  })

  it('작성자와 답한 사람을 「이름(사번) / 부서」로 보여 주고, 고친 글에는 수정됨을 붙인다', async () => {
    stubApi(inquiry({ editedAt: '2026-11-03T12:00:00+09:00' }))
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('홍길동(1546285) / 회계팀')
    expect(wrapper.find('tbody tr td').text()).toContain('관리자(1000001)')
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

  it('답이 없으면 표에 빈 목록 문구를 보여 준다', async () => {
    stubApi(inquiry({ replyCount: 0, replies: [] }))
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('답변 (0건)')
    expect(wrapper.find('tbody').text()).toContain('아직 답이 없습니다.')
  })

  it('없거나 볼 수 없는 문의는 찾을 수 없다고 알린다', async () => {
    stubApi(null)
    const wrapper = await mountDetail('5')

    expect(wrapper.text()).toContain('문의를 찾을 수 없습니다.')
  })
})
