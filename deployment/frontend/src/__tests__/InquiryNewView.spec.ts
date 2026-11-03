// 문의 쓰기(INQ-02 화면, S15P31A406-434): 필수 값 검사, 관련 앱 미리 고르기, 접수 뒤 상세 이동을 봅니다.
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
    author: { memberId: 1, name: '홍길동' },
    replyCount: 0,
    lastRepliedAt: null,
    createdAt: '2026-11-03T10:00:00+09:00',
    updatedAt: '2026-11-03T10:00:00+09:00',
    content: '내용',
    errorCode: null,
    errorMessage: null,
    closedAt: null,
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
