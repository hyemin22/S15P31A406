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

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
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

/** 이 프로젝트 값으로 바꿔 화면을 띄웁니다. */
async function mountProject(overrides: Partial<ProjectDetail>) {
  return mountView(
    vi.fn<typeof fetch>(async () =>
      jsonResponse(200, { data: { ...PROJECT, ...overrides } }),
    ) as unknown as ReturnType<typeof fetchFor>,
  )
}

/** 제목 옆 버튼 묶음(PageHeader의 actions) */
function headerActions(wrapper: Awaited<ReturnType<typeof mountView>>): HTMLElement {
  return wrapper.find('h2').element.parentElement!.parentElement!.lastElementChild as HTMLElement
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
    // 서비스 주소 설명은 라벨 옆이 아니라 값 아래 줄에 둡니다.
    const serviceUrl = [...document.querySelectorAll('#project-edit-form span.font-bold')].find(
      (label) => label.textContent?.trim() === '서비스 주소',
    )!
    expect([...serviceUrl.parentElement!.children].map((el) => el.textContent?.trim())).toEqual([
      '서비스 주소',
      'https://sales-dashboard.gscode.co.kr',
      '바꿀 수 없습니다',
    ])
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
    expect(wrapper.find('a[href="/projects/3/publish"]').text()).toBe('전체 공개 요청하기')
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

  it('운영 중이면 제목 옆에 앱 구성에 맞는 접속 버튼을 새 탭 링크로 둔다', async () => {
    const dashboard = headerActions(await mountView(fetchFor()))
    const open = dashboard.querySelector<HTMLAnchorElement>(
      'a[href="https://sales-dashboard.gscode.co.kr"]',
    )!
    expect(open.textContent).toContain('대시보드 접속하기')
    expect(open.textContent).toContain('새 탭에서 열림')
    expect(open.target).toBe('_blank')
    expect(open.rel).toBe('noopener noreferrer')
    document.body.innerHTML = ''

    for (const type of ['FE_BE', 'FE_BE_DB'] as const) {
      const webApp = headerActions(await mountProject({ type }))
      expect(webApp.textContent).toContain('웹앱 접속하기')
      document.body.innerHTML = ''
    }
    expect(headerActions(await mountProject({ type: 'FE_ONLY' })).textContent).toContain(
      '대시보드 접속하기',
    )
  })

  it('확인용 배포 전이면 제목 옆과 내 앱 관리에서 플랫폼 확인 화면으로 보낸다', async () => {
    const wrapper = await mountProject({
      type: 'FE_BE',
      status: 'DEVELOPING',
      deployImageName: null,
      developImageName: null,
    })

    const header = headerActions(wrapper).querySelector('a[href="/projects/3/dev-deploy"]')
    expect(header?.textContent?.trim()).toBe('웹앱 화면을 플랫폼에서 확인하기')
    const links = wrapper.findAll('a[href="/projects/3/dev-deploy"]')
    expect(links).toHaveLength(2)
    expect(links.map((link) => link.text())).toEqual([
      '웹앱 화면을 플랫폼에서 확인하기',
      '웹앱 화면을 플랫폼에서 확인하기',
    ])
    expect(wrapper.find('a[href="/projects/3/publish"]').exists()).toBe(false)
  })

  it('확인용 배포를 마쳤고 공개 전이면 제목 옆에 전체 공개 요청 버튼을 두고, 내 앱 관리에서 다시 배포한다', async () => {
    const wrapper = await mountProject({ status: 'DEVELOPING', deployImageName: null })

    const header = headerActions(wrapper)
    expect(header.querySelector('a[href="/projects/3/publish"]')?.textContent?.trim()).toBe(
      '전체 공개 요청하기',
    )
    expect(header.querySelector('a[href="/projects/3/dev-deploy"]')).toBeNull()
    expect(wrapper.find('a[href="/projects/3/dev-deploy"]').text()).toBe('다시 배포')
    expect(wrapper.text()).not.toContain('화면을 플랫폼에서 확인하기')
    expect(wrapper.text()).not.toContain('비공개 전환하기')
  })

  it('공개된 앱의 내 앱 관리에서도 확인용 배포 버튼을 다시 배포로 부른다', async () => {
    const wrapper = await mountView(fetchFor())

    expect(wrapper.findAll('a[href="/projects/3/dev-deploy"]').map((link) => link.text())).toEqual([
      '다시 배포',
    ])
  })

  it('담당자가 저장소 연결 전이면 공개 전 앱에 누를 수 없는 안내를 둔다', async () => {
    const header = headerActions(
      await mountProject({ status: 'DEVELOPING', deployImageName: null, repoUrl: null }),
    )

    expect(header.querySelectorAll('a')).toHaveLength(0)
    const notice = [...header.querySelectorAll('button')].find(
      (button) => button.textContent?.trim() !== '수정',
    )!
    expect(notice.textContent?.trim()).toBe('아직 공개 전입니다')
    expect(notice.disabled).toBe(true)
  })

  it('담당자가 아니면 공개 전 앱에 제목 옆 버튼을 두지 않고, 운영 중이면 접속 버튼만 둔다', async () => {
    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const developing = await mountProject({
      status: 'DEVELOPING',
      deployImageName: null,
      developImageName: null,
    })
    expect(headerActions(developing).querySelectorAll('a, button')).toHaveLength(0)
    document.body.innerHTML = ''

    const operating = headerActions(await mountView(fetchFor()))
    expect(operating.querySelectorAll('a, button')).toHaveLength(1)
    expect(operating.querySelector('a')?.textContent).toContain('대시보드 접속하기')
  })

  it('담당자가 아닌 사람에게는 확인용 주소 · 저장소를 보여 주지 않는다', async () => {
    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const wrapper = await mountView(fetchFor())

    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(false)
    expect(
      wrapper.find('a[href="https://gitlab.example.com/gscode/sales-dashboard"]').exists(),
    ).toBe(false)
    expect(wrapper.text()).not.toContain('관리 정보')
  })

  it('담당자가 아닌 관리자에게 관리 정보로 확인용 주소 · 저장소만 보여 주고 제작자 버튼은 두지 않는다', async () => {
    sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
    for (const overrides of [
      {},
      { status: 'DEVELOPING', deployImageName: null, developImageName: 'gscode/a@sha256:2' },
      { status: 'DEVELOPING', deployImageName: null, developImageName: null, repoUrl: null },
    ] as Partial<ProjectDetail>[]) {
      const wrapper = await mountProject(overrides)

      expect(wrapper.text()).toContain('관리 정보')
      expect(wrapper.text()).not.toContain('내 앱 관리')
      const dev = wrapper.find('dd a[href="https://sales-dashboard.dev.gscode.co.kr"]')
      expect(dev.attributes('target')).toBe('_blank')
      expect(dev.text()).toContain('새 탭에서 열림')
      for (const path of ['repository', 'dev-deploy', 'publish']) {
        expect(wrapper.find(`a[href="/projects/3/${path}"]`).exists()).toBe(false)
      }
      expect(wrapper.text()).not.toContain('비공개 전환하기')
      // 제목 옆에는 관리자 수정 버튼만 둡니다.
      const header = headerActions(wrapper)
      expect([...header.querySelectorAll('a, button')].map((el) => el.textContent?.trim())).toEqual(
        ['수정'],
      )
      document.body.innerHTML = ''
    }

    const repo = (await mountView(fetchFor())).find(
      'dd a[href="https://gitlab.example.com/gscode/sales-dashboard"]',
    )
    expect(repo.attributes('target')).toBe('_blank')
    expect(repo.text()).toContain('gscode/sales-dashboard')
  })

  it('확인용 배포를 마친 만드는 중 앱의 단계 배지를 확인용 배포 완료로 부른다', async () => {
    const devDeployed = await mountProject({ status: 'DEVELOPING', deployImageName: null })
    expect(devDeployed.find('[data-slot=badge]').text()).toBe('확인용 배포 완료')
    document.body.innerHTML = ''

    const before = await mountProject({
      status: 'DEVELOPING',
      deployImageName: null,
      developImageName: null,
    })
    expect(before.find('[data-slot=badge]').text()).toBe('만드는 중')
  })

  it('공개된 앱의 내 앱 관리에 준비 중인 비공개 전환 버튼을 누를 수 없게 둔다', async () => {
    const wrapper = await mountView(fetchFor())

    const unpublish = wrapper.findAll('button').find((b) => b.text() === '비공개 전환하기')!
    expect(unpublish.attributes('aria-disabled')).toBe('true')
    const noteId = unpublish.attributes('aria-describedby')!
    expect(wrapper.find(`[id="${noteId}"]`).text()).toBe('준비 중')
  })

  it('위치 표시 첫 항목은 제작자에게 대시보드, 다른 사람에게 앱 스토어로 둔다', async () => {
    const owner = await mountView(fetchFor())
    const ownerCrumb = owner.find('nav[aria-label="위치"] a')
    expect(ownerCrumb.text()).toBe('대시보드')
    expect(ownerCrumb.attributes('href')).toBe('/dashboard')
    owner.unmount()

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const visitor = await mountView(fetchFor())
    const visitorCrumb = visitor.find('nav[aria-label="위치"] a')
    expect(visitorCrumb.text()).toBe('앱 스토어')
    expect(visitorCrumb.attributes('href')).toBe('/apps')
  })

  describe('앱 관리 목록에서 들어오면', () => {
    beforeEach(() => window.history.replaceState({ from: 'admin-apps' }, ''))
    afterEach(() => window.history.replaceState(null, ''))

    it('관리자에게 위치 표시 첫 항목을 앱 관리로 두고, 지우면 앱 관리로 돌아간다', async () => {
      sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
      const replace = vi.spyOn(router, 'replace')
      const wrapper = await mountView(fetchFor(undefined, new Response(null, { status: 204 })))
      const crumb = wrapper.find('nav[aria-label="위치"] a')
      expect(crumb.text()).toBe('앱 관리')
      expect(crumb.attributes('href')).toBe('/admin/apps')
      expect(editButton(wrapper)).toBeDefined()

      await openDeleteDialog(wrapper)
      await setDialogValue('#delete-confirmation', 'sales-dashboard')
      dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
      await flushPromises()
      expect(replace).toHaveBeenCalledWith({ name: 'admin-apps' })
      replace.mockRestore()
    })

    it('관리자가 아니면 앱 관리로 두지 않는다', async () => {
      sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
      const wrapper = await mountView(fetchFor())
      expect(wrapper.find('nav[aria-label="위치"] a').text()).toBe('앱 스토어')
    })
  })

  it('정보에 공개 범위를 두지 않고, 분류를 배지로 보여 준다', async () => {
    const wrapper = await mountView(fetchFor())

    expect(wrapper.findAll('dt').map((dt) => dt.text())).not.toContain('공개 범위')
    expect(wrapper.text()).not.toContain('사내 전체')
    expect(wrapper.find('[data-slot=badge][data-variant=secondary]').text()).toBe('대시보드')
  })
})
