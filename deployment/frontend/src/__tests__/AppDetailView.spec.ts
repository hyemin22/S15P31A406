// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다. 역할과 회원 ID는 테스트마다 바꿉니다.
const sessionInfo = { value: { memberId: '11', roles: ['DEVELOPER'] } }
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: sessionInfo,
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ProjectDetail } from '../api/project'
import router from '../router'
import AppDetailView from '../views/AppDetailView.vue'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: '지역별 판매량',
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: 'gscode/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode/sales-dashboard',
  repoCloneUrl: 'https://gitlab.example.com/gscode/sales-dashboard.git',
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  deployImageName: 'gscode/sales-dashboard@sha256:1',
  developImageName: 'gscode/sales-dashboard@sha256:1',
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function fetchFor(update?: Response, remove?: Response) {
  return vi.fn<typeof fetch>(async (input, init) => {
    if (String(input) !== '/api/v1/projects/3') throw new Error(`예상하지 못한 호출: ${input}`)
    if (init?.method === 'PATCH') return update!
    if (init?.method === 'DELETE') return remove!
    return jsonResponse(200, { data: PROJECT })
  })
}

function deleteDialogButton(): HTMLButtonElement {
  const button = [
    ...document.querySelectorAll<HTMLButtonElement>('button[form=project-delete-form]'),
  ][0]
  if (!button) throw new Error('삭제 확인 버튼이 없습니다.')
  return button
}

async function openDeleteDialog(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await wrapper
    .findAll('button')
    .find((b) => b.text() === '삭제')!
    .trigger('click')
  await flushPromises()
}

async function mountView(fetchMock: ReturnType<typeof fetchFor>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AppDetailView, {
    props: { projectId: 3 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function editButton(wrapper: Awaited<ReturnType<typeof mountView>>) {
  return wrapper.findAll('button').find((b) => b.text() === '수정')
}

/** 다이얼로그는 body로 순간이동하므로 document에서 찾습니다. */
function dialogInput<T extends HTMLElement>(selector: string): T {
  const element = document.querySelector<T>(selector)
  if (!element) throw new Error(`${selector}가 없습니다.`)
  return element
}

async function setDialogValue(selector: string, value: string) {
  const element = dialogInput<HTMLInputElement | HTMLTextAreaElement>(selector)
  element.value = value
  element.dispatchEvent(new Event('input'))
  await flushPromises()
}

afterEach(() => {
  sessionInfo.value = { memberId: '11', roles: ['DEVELOPER'] }
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('AppDetailView', () => {
  it('담당 현업자는 이름과 설명을 고칠 수 있고 서비스 주소는 바꿀 수 없다', async () => {
    const fetchMock = fetchFor(
      jsonResponse(200, { data: { ...PROJECT, name: '지역 판매량', description: null } }),
    )
    const wrapper = await mountView(fetchMock)

    await editButton(wrapper)!.trigger('click')
    await flushPromises()
    expect(dialogInput<HTMLInputElement>('#edit-name').value).toBe('판매량 대시보드')
    expect(document.body.textContent).toContain('바꿀 수 없습니다')
    await setDialogValue('#edit-name', ' 지역 판매량 ')
    await setDialogValue('#edit-description', '  ')
    dialogInput<HTMLFormElement>('#project-edit-form').dispatchEvent(new Event('submit'))
    await flushPromises()

    const [, init] = fetchMock.mock.calls.find(([, request]) => request?.method === 'PATCH')!
    expect(JSON.parse(String(init?.body))).toEqual({ name: '지역 판매량', description: null })
    expect(wrapper.find('h2').text()).toBe('지역 판매량')
    expect(wrapper.text()).toContain('설명이 없습니다.')
  })

  it('이름이 겹치면 서버 메시지를 보여 주고 창을 닫지 않는다', async () => {
    const wrapper = await mountView(
      fetchFor(
        jsonResponse(409, {
          error: { code: 'ERR-PROJ-02', message: '이미 사용 중인 프로젝트 이름입니다.' },
        }),
      ),
    )

    await editButton(wrapper)!.trigger('click')
    await flushPromises()
    await setDialogValue('#edit-name', '판매 실적')
    dialogInput<HTMLFormElement>('#project-edit-form').dispatchEvent(new Event('submit'))
    await flushPromises()

    expect(document.querySelector('[role=alert]')?.textContent?.trim()).toBe(
      '이미 사용 중인 프로젝트 이름입니다.',
    )
    expect(document.querySelector('#edit-name')).not.toBeNull()
    expect(wrapper.find('h2').text()).toBe('판매량 대시보드')
  })

  it('담당자가 아니면 수정 버튼이 없고, 관리자는 있다', async () => {
    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    expect(editButton(await mountView(fetchFor()))).toBeUndefined()
    document.body.innerHTML = ''

    sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
    expect(editButton(await mountView(fetchFor()))).toBeDefined()
  })

  it('서비스 주소를 입력해야 삭제할 수 있고, 지우면 대시보드로 돌아간다', async () => {
    const fetchMock = fetchFor(undefined, new Response(null, { status: 204 }))
    const replace = vi.spyOn(router, 'replace')
    const wrapper = await mountView(fetchMock)

    await openDeleteDialog(wrapper)
    expect(deleteDialogButton().disabled).toBe(true)
    await setDialogValue('#delete-confirmation', 'sales')
    expect(deleteDialogButton().disabled).toBe(true)
    await setDialogValue('#delete-confirmation', 'sales-dashboard')
    expect(deleteDialogButton().disabled).toBe(false)
    dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/projects/3',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(replace).toHaveBeenCalledWith({ name: 'dashboard' })
    replace.mockRestore()
  })

  it('공개 심사 중이라 삭제가 거절되면 이유를 보여 주고 창을 닫지 않는다', async () => {
    const wrapper = await mountView(
      fetchFor(
        undefined,
        jsonResponse(409, {
          error: {
            code: 'ERR-PROJ-07',
            message:
              '승인 대기 중인 공개 요청이 있어 삭제할 수 없습니다. 요청을 먼저 취소해 주세요.',
          },
        }),
      ),
    )

    await openDeleteDialog(wrapper)
    await setDialogValue('#delete-confirmation', 'sales-dashboard')
    dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
    await flushPromises()

    expect(document.querySelector('[role=alert]')?.textContent).toContain(
      '요청을 먼저 취소해 주세요',
    )
    expect(document.querySelector('#delete-confirmation')).not.toBeNull()
  })

  it('담당 현업자에게 이관 링크를 보여 주고, 담당자가 아니면 이관 · 삭제 카드가 없다', async () => {
    const owner = await mountView(fetchFor())
    expect(owner.find('a[href="/projects/3/transfer"]').text()).toBe('이관')
    document.body.innerHTML = ''

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const other = await mountView(fetchFor())
    expect(other.text()).not.toContain('이관 · 삭제')
  })

  it('확인용 버전이 공개된 버전과 같으면 공개 요청 링크를 숨기고, 새 버전이면 보여 준다', async () => {
    const same = await mountView(fetchFor())
    expect(same.find('a[href="/projects/3/publish"]').exists()).toBe(false)
    document.body.innerHTML = ''

    const newer = vi.fn<typeof fetch>(async () =>
      jsonResponse(200, {
        data: { ...PROJECT, developImageName: 'gscode/sales-dashboard@sha256:2' },
      }),
    )
    const wrapper = await mountView(newer as unknown as ReturnType<typeof fetchFor>)
    expect(wrapper.find('a[href="/projects/3/publish"]').text()).toBe('공개 요청')
  })

  it('서비스 주소 · 확인용 주소 · 저장소를 새 탭 링크로 보여 준다', async () => {
    const wrapper = await mountView(fetchFor())

    const links = [
      ['https://sales-dashboard.gscode.co.kr', 'https://sales-dashboard.gscode.co.kr'],
      ['https://sales-dashboard.dev.gscode.co.kr', 'https://sales-dashboard.dev.gscode.co.kr'],
      ['https://gitlab.example.com/gscode/sales-dashboard', 'gscode/sales-dashboard'],
    ]
    for (const [href, text] of links) {
      const link = wrapper.find(`dd a[href="${href}"]`)
      expect(link.attributes('target')).toBe('_blank')
      expect(link.attributes('rel')).toBe('noopener noreferrer')
      expect(link.text()).toContain(text)
      expect(link.text()).toContain('새 탭에서 열림')
    }
  })

  it('주소가 없거나 http · https 주소가 아니면 링크 없이 글자로 보여 준다', async () => {
    const wrapper = await mountView(
      vi.fn<typeof fetch>(async () =>
        jsonResponse(200, {
          data: {
            ...PROJECT,
            serviceUrl: 'javascript:alert(1)',
            devServiceUrl: '',
            repoUrl: null,
            repoWebUrl: null,
            repoCloneUrl: null,
          },
        }),
      ),
    )

    expect(wrapper.findAll('dd a')).toHaveLength(0)
    expect(wrapper.text()).toContain('javascript:alert(1)')
    expect(wrapper.text()).toContain('연결 전')
  })
})
