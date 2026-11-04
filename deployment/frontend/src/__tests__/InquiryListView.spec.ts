// 문의 목록(INQ-01 화면, S15P31A406-434): 표 · 전체/내 문의 전환 · 조회 조건이 주소와 API 쿼리로 이어지는지 봅니다.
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

import type { InquirySummary } from '../api/inquiry'
import router from '../router'
import InquiryListView from '../views/InquiryListView.vue'
import XDropdown from '../components/x/XDropdown.vue'

function summary(overrides: Partial<InquirySummary>): InquirySummary {
  return {
    inquiryId: 12,
    category: 'PLATFORM',
    inquiryType: 'DEV_DEPLOY',
    title: '확인용 배포가 반복 실패',
    status: 'RECEIVED',
    source: 'PORTAL',
    project: { projectId: 3, name: '채용 현황' },
    author: { memberId: 1, name: '홍길동', employeeNo: '1546285', department: '회계팀' },
    replyCount: 0,
    lastRepliedAt: null,
    createdAt: '2026-11-03T10:00:00+09:00',
    updatedAt: '2026-11-03T10:00:00+09:00',
    ...overrides,
  }
}

const fetchMock = vi.fn<typeof fetch>()

function stubList(rows: InquirySummary[]) {
  fetchMock.mockImplementation(
    async () =>
      new Response(JSON.stringify({ data: rows, page: 1, totalCount: rows.length }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
  )
  vi.stubGlobal('fetch', fetchMock)
}

function lastUrl(): string {
  const calls = fetchMock.mock.calls
  return String(calls[calls.length - 1]?.[0])
}

async function mountList(path = '/inquiries') {
  await router.push(path)
  const wrapper = mount(InquiryListView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

enableAutoUnmount(afterEach)

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('InquiryListView', () => {
  it('문의 번호 · 분류 · 상태 · 접수 경로를 그리드 표로 보여 준다', async () => {
    stubList([
      summary({ replyCount: 2 }),
      summary({
        inquiryId: 13,
        category: 'SECURITY',
        inquiryType: 'SECURITY_POLICY',
        title: '보안 검사 예외',
        status: 'ANSWERED',
        source: 'MCP',
        project: null,
        author: { memberId: 2, name: '김철수', employeeNo: null, department: null },
      }),
    ])
    const wrapper = await mountList()

    expect(lastUrl()).toBe('/api/v1/inquiries?page=1&size=10')
    expect(wrapper.find('.x-table--grid').exists()).toBe(true)
    const [first, second] = wrapper.findAll('tbody tr')
    expect(first!.text()).toContain('#12')
    expect(first!.text()).toContain('배포 플랫폼')
    expect(first!.text()).toContain('확인용 배포')
    expect(first!.text()).not.toContain('답 2')
    expect(first!.text()).toContain('접수')
    expect(first!.text()).toContain('포털')
    expect(first!.text()).toContain('홍길동(1546285) / 회계팀')
    expect(first!.get('a').attributes('href')).toBe('/inquiries/12')
    expect(second!.text()).toContain('보안 검사 · 정책 질문')
    expect(second!.text()).toContain('답변 완료')
    expect(second!.text()).toContain('AI 도구')
    expect(second!.text()).toContain('—')
    expect(second!.text()).toContain('김철수')
    expect(second!.text()).not.toContain('김철수(')
  })

  it('행 아무 곳이나 누르면 문의 상세로 간다', async () => {
    stubList([summary({})])
    const wrapper = await mountList()

    await wrapper.get('tbody tr td:nth-child(2)').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.fullPath).toBe('/inquiries/12')
  })

  it('내 문의로 바꾸면 mine=true로 다시 불러오고, 조건은 검색을 눌러야 주소와 쿼리에 들어간다', async () => {
    stubList([])
    const wrapper = await mountList()

    const mineButton = wrapper.findAll('button').find((button) => button.text() === '내 문의')
    await mineButton!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.mine).toBe('true')
    expect(lastUrl()).toContain('mine=true')
    expect(wrapper.text()).toContain('아직 올린 문의가 없습니다.')

    const category = wrapper
      .findAllComponents(XDropdown)
      .find((item) => item.find('[aria-label="카테고리"]').exists())
    category!.vm.$emit('update:modelValue', 'DATA')
    await wrapper.get('input[aria-label="제목 · 작성자 검색"]').setValue('  연결  ')
    expect(router.currentRoute.value.query.category).toBeUndefined()

    const searchButton = wrapper.findAll('button').find((button) => button.text() === '검색')
    await searchButton!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({
      mine: 'true',
      category: 'DATA',
      keyword: '연결',
    })
    expect(lastUrl()).toBe(
      '/api/v1/inquiries?mine=true&category=DATA&keyword=%EC%97%B0%EA%B2%B0&page=1&size=10',
    )
    expect(wrapper.text()).toContain('조건에 맞는 문의가 없습니다.')
  })
})
