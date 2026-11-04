// 문의 쓰기(INQ-02 화면, S15P31A406-434): 필수 값 검사, 관련 앱 미리 고르기, 접수 뒤 상세 이동을 봅니다.
// 같은 화면의 고치기 모드(INQ-07, S15P31A406-490)와 첨부 올리기 · 빼기(S15P31A406-491)도 봅니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '1', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'

import router from '../router'
import InquiryNewView from '../views/InquiryNewView.vue'
import XDropdown from '../components/x/XDropdown.vue'

const fetchMock = vi.fn<typeof fetch>()

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function detail(overrides: Record<string, unknown> = {}) {
  return {
    inquiryId: 21,
    category: 'PLATFORM',
    inquiryType: 'DEV_DEPLOY',
    title: '확인용 배포 실패',
    status: 'RECEIVED',
    source: 'PORTAL',
    project: null,
    author: { memberId: 1, name: '홍길동', employeeNo: '1546285', department: '회계팀' },
    replyCount: 0,
    lastRepliedAt: null,
    createdAt: '2026-11-03T10:00:00+09:00',
    updatedAt: '2026-11-03T10:00:00+09:00',
    content: '내용',
    errorCode: null,
    errorMessage: null,
    closedAt: null,
    editedAt: null,
    attachments: [],
    portalUrl: 'https://localhost:5173/inquiries/21',
    replies: [],
    ...overrides,
  }
}

/** 내 대시보드(PROJ-08)는 앱 하나, 문의 접수(INQ-01)는 [created]를 돌려줍니다. 다른 요청은 상세로 이동한 뒤의 조회입니다. */
function stubApi(created = detail()) {
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    if (url.endsWith('/dashboard/me')) {
      return json(200, {
        data: {
          summary: { total: 1, developing: 1, pendingReview: 0, operating: 0, stopped: 0 },
          projects: [{ projectId: 3, name: '채용 현황' }],
        },
      })
    }
    if (url.endsWith('/inquiries') && init?.method === 'POST') return json(201, { data: created })
    return json(200, { data: created })
  })
  vi.stubGlobal('fetch', fetchMock)
}

function postedBody(): Record<string, unknown> | undefined {
  const call = fetchMock.mock.calls.find(
    ([url, init]) => String(url).endsWith('/inquiries') && init?.method === 'POST',
  )
  return call ? JSON.parse(String(call[1]?.body)) : undefined
}

/** 고치기(INQ-07): 지금 글은 [current], 저장(PATCH)은 [saved] 응답을 돌려줍니다. */
function stubEdit(
  current: ReturnType<typeof detail>,
  saved: { status: number; body: unknown } = { status: 200, body: { data: current } },
) {
  fetchMock.mockReset()
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    if (url.endsWith('/dashboard/me')) {
      return json(200, {
        data: {
          summary: { total: 1, developing: 1, pendingReview: 0, operating: 0, stopped: 0 },
          projects: [{ projectId: 3, name: '채용 현황' }],
        },
      })
    }
    if (init?.method === 'PATCH') return json(saved.status, saved.body)
    return json(200, { data: current })
  })
  vi.stubGlobal('fetch', fetchMock)
}

async function mountEdit() {
  await router.push('/inquiries/21/edit')
  const wrapper = mount(InquiryNewView, {
    props: { inquiryId: 21 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

async function mountForm(path = '/inquiries/new') {
  await router.push(path)
  const wrapper = mount(InquiryNewView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

function choose(wrapper: Awaited<ReturnType<typeof mountForm>>, label: string, value: unknown) {
  wrapper
    .findAllComponents(XDropdown)
    .find((item) => item.find(`[aria-label="${label}"]`).exists())!
    .vm.$emit('update:modelValue', value)
}

function submitButton(wrapper: Awaited<ReturnType<typeof mountForm>>) {
  return wrapper.findAll('button').find((button) => button.text() === '접수')!
}

enableAutoUnmount(afterEach)

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('InquiryNewView', () => {
  it('제목 · 분류 · 내용을 쓰지 않으면 보내지 않고, 다섯 단계 머리말만 있는 내용도 막는다', async () => {
    stubApi()
    const wrapper = await mountForm()

    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toContain('하려던 작업:')
    expect(wrapper.text()).toContain('다른 사용자도 이 문의를 볼 수 있습니다')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(postedBody()).toBeUndefined()
    expect(wrapper.text()).toContain('필수 입력 항목입니다.')
    expect(wrapper.text()).toContain('내용을 써 주세요.')
  })

  it('다 쓰고 접수하면 앞뒤 공백을 지워 보내고 문의 상세로 간다', async () => {
    stubApi()
    const wrapper = await mountForm()

    await wrapper.get('input[aria-label="제목"]').setValue('  확인용 배포 실패  ')
    choose(wrapper, '카테고리', 'PLATFORM')
    await flushPromises()
    choose(wrapper, '문의 유형', 'DEV_DEPLOY')
    await wrapper.get('input[aria-label="오류 코드"]').setValue(' ERR-COMMON-07 ')
    await wrapper
      .get('textarea')
      .setValue('하려던 작업: 다시 배포\n\n발생한 문제: 플랫폼 처리 실패')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(postedBody()).toEqual({
      inquiryType: 'DEV_DEPLOY',
      title: '확인용 배포 실패',
      content: '하려던 작업: 다시 배포\n\n발생한 문제: 플랫폼 처리 실패',
      projectId: null,
      errorCode: 'ERR-COMMON-07',
      errorMessage: null,
    })
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21')
  })

  it('카테고리를 바꾸면 맞지 않는 문의 유형을 비우고, 보안 사고를 고르면 공개 범위를 알린다', async () => {
    stubApi()
    const wrapper = await mountForm()

    choose(wrapper, '카테고리', 'SECURITY')
    await flushPromises()
    choose(wrapper, '문의 유형', 'SECURITY_INCIDENT')
    await flushPromises()
    expect(wrapper.text()).toContain(
      '보안 사고 · 접근 통제 이상 문의는 작성자와 관리자만 볼 수 있습니다.',
    )

    choose(wrapper, '카테고리', 'DATA')
    await flushPromises()
    expect(wrapper.text()).not.toContain(
      '보안 사고 · 접근 통제 이상 문의는 작성자와 관리자만 볼 수 있습니다.',
    )
  })

  it('고치기는 지금 글로 채우고, 저장하면 보낸 값으로 모두 바꾸는 PATCH를 보낸 뒤 상세로 간다', async () => {
    const current = detail({
      inquiryType: 'APP_RUNTIME',
      project: { projectId: 9, name: '출장 신청' },
      errorCode: 'ERR-COMMON-07',
      content: '원래 내용',
    })
    stubEdit(current)
    const wrapper = await mountEdit()

    expect(wrapper.text()).toContain('문의 고치기')
    expect((wrapper.get('input[aria-label="제목"]').element as HTMLInputElement).value).toBe(
      '확인용 배포 실패',
    )
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toBe('원래 내용')
    await wrapper.get('input[aria-label="제목"]').setValue('확인용 배포가 처리 단계에서 실패')
    await wrapper.get('input[aria-label="오류 코드"]').setValue('')
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '저장')!
      .trigger('click')
    await flushPromises()

    const call = fetchMock.mock.calls.find(([, init]) => init?.method === 'PATCH')!
    expect(String(call[0])).toBe('/api/v1/inquiries/21')
    expect(JSON.parse(String(call[1]?.body))).toEqual({
      inquiryType: 'APP_RUNTIME',
      title: '확인용 배포가 처리 단계에서 실패',
      content: '원래 내용',
      projectId: 9,
      errorCode: null,
      errorMessage: null,
    })
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21')
  })

  it('남의 문의나 종료된 문의를 고치려 하면 상세로 돌려보낸다', async () => {
    stubEdit(
      detail({ author: { memberId: 5, name: '김철수', employeeNo: null, department: null } }),
    )
    await mountEdit()
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21')

    stubEdit(detail({ status: 'CLOSED', closedAt: '2026-11-03T12:00:00+09:00' }))
    const wrapper = await mountEdit()
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21')
    expect(wrapper.find('textarea').exists()).toBe(false)
  })

  it('고친 글이 내 다른 열린 문의와 같으면 겹치는 문의 번호를 알린다', async () => {
    stubEdit(detail(), {
      status: 409,
      body: {
        error: {
          code: 'ERR-INQ-05',
          message: '같은 문의가 이미 있습니다.',
          fields: [
            { field: 'title', reason: '종료 전 문의 #12과 문의 유형 · 관련 앱 · 제목이 같습니다.' },
          ],
        },
      },
    })
    const wrapper = await mountEdit()

    await wrapper
      .findAll('button')
      .find((button) => button.text() === '저장')!
      .trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('#12')
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21/edit')
  })

  it('첨부를 고르거나 붙여 넣으면 접수한 뒤 그 문의에 하나씩 올린다', async () => {
    stubApi()
    const wrapper = await mountForm()

    await wrapper.get('input[aria-label="제목"]').setValue('확인용 배포 실패')
    choose(wrapper, '카테고리', 'PLATFORM')
    await flushPromises()
    choose(wrapper, '문의 유형', 'DEV_DEPLOY')
    await wrapper.get('textarea').setValue('발생한 문제: 플랫폼 처리 실패')
    const picker = wrapper.get('.x-file-uploader input[type="file"]')
    Object.defineProperty(picker.element, 'files', {
      value: [new File(['%PDF-1.7'], '보고서.pdf'), new File(['MZ'], 'setup.exe')],
    })
    await picker.trigger('change')
    const paste = new Event('paste', { bubbles: true, cancelable: true })
    Object.defineProperty(paste, 'clipboardData', {
      value: { files: [new File(['png'], 'image.png', { type: 'image/png' })] },
    })
    wrapper.get('textarea').element.dispatchEvent(paste)
    await flushPromises()
    expect(paste.defaultPrevented).toBe(true)
    expect(wrapper.text()).toContain('보고서.pdf')
    expect(wrapper.text()).toMatch(/스크린샷-\d{8}-\d{6}\.png/)
    expect(wrapper.text()).not.toContain('setup.exe')

    await submitButton(wrapper).trigger('click')
    await flushPromises()
    const uploads = fetchMock.mock.calls.filter(([url]) =>
      String(url).endsWith('/inquiries/21/attachments'),
    )
    expect(uploads.map(([, init]) => ((init!.body as FormData).get('file') as File).name)).toEqual([
      '보고서.pdf',
      expect.stringMatching(/^스크린샷-/),
    ])
    expect(router.currentRoute.value.fullPath).toBe('/inquiries/21')
  })

  it('고치기에서 뺀 첨부는 저장할 때 뺀다', async () => {
    stubEdit(
      detail({
        attachments: [
          {
            attachmentId: 5,
            fileName: '이전.png',
            contentType: 'image/png',
            sizeBytes: 10,
            createdAt: '2026-11-03T10:00:00+09:00',
          },
        ],
      }),
    )
    const wrapper = await mountEdit()
    expect(wrapper.text()).toContain('이전.png')

    await wrapper.get('.x-file-uploader tbody input[type="checkbox"]').setValue(true)
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '빼기')!
      .trigger('click')
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '저장')!
      .trigger('click')
    await flushPromises()

    const removed = fetchMock.mock.calls.find(([, init]) => init?.method === 'DELETE')!
    expect(String(removed[0])).toBe('/api/v1/inquiries/21/attachments/5')
  })

  it('앱 상세에서 오면 관련 앱과 배포 플랫폼 카테고리가 골라져 있다', async () => {
    stubApi(detail({ project: { projectId: 3, name: '채용 현황' } }))
    const wrapper = await mountForm('/inquiries/new?projectId=3')

    await wrapper.get('input[aria-label="제목"]').setValue('권한 확인 요청')
    choose(wrapper, '문의 유형', 'DEV_DEPLOY')
    await wrapper.get('textarea').setValue('요청 사항: 권한 확인')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(postedBody()).toMatchObject({ projectId: 3, inquiryType: 'DEV_DEPLOY' })
  })
})
