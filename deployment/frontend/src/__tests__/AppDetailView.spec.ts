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

// 서버 로그 카드(LOG-01)는 AppLogsSection.spec.ts에서 검증합니다. 이 화면 테스트에서는 응답을 기다리게 둡니다.
vi.mock('../api/appLogs', () => ({ getAppLogs: () => new Promise(() => {}) }))
// 앱 DB 카드(ADB-01)는 AppDatabaseSection.spec.ts에서 검증합니다. 이 화면 테스트에서는 응답을 기다리게 둡니다.
vi.mock('../api/appDatabase', () => ({
  WRITE_CONFIRM_REQUIRED: 'ERR-ADB-03',
  getAppDatabase: () => new Promise(() => {}),
}))
// 이전 버전으로 되돌리기 카드(DEP-12)는 AppRollbackSection.spec.ts에서 검증합니다. 이 화면 테스트에서는 응답을 기다리게 둡니다.
vi.mock('../api/rollback', () => ({ getRollbackVersions: () => new Promise(() => {}) }))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'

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
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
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
  mounted.push(wrapper)
  await flushPromises()
  return wrapper
}

const mounted: VueWrapper[] = []

/**
 * 띄운 화면을 모두 내린 뒤 body를 비웁니다.
 * DOM만 비우면 살아 있는 화면이 세션 변경에 다시 그려지다 사라진 노드를 만나 오류가 납니다.
 */
function unmountAll() {
  mounted.splice(0).forEach((wrapper) => {
    if (!wrapper.vm.$.isUnmounted) wrapper.unmount()
  })
  document.body.innerHTML = ''
}

/** 서버가 있는 앱의 환경 변수 카드가 부르는 ENV-01 응답(비어 있음) */
const EMPTY_ENV = {
  projectId: 3,
  variables: [],
  runningEnvs: [],
  maxVariables: 50,
  maxValueBytes: 4096,
}

/** 이 프로젝트 값으로 바꿔 화면을 띄웁니다. */
async function mountProject(overrides: Partial<ProjectDetail>) {
  return mountView(
    vi.fn<typeof fetch>(async (input) =>
      String(input).endsWith('/env')
        ? jsonResponse(200, { data: EMPTY_ENV })
        : jsonResponse(200, { data: { ...PROJECT, ...overrides } }),
    ) as unknown as ReturnType<typeof fetchFor>,
  )
}

/** 제목 옆 버튼 묶음(PageHeader의 actions에 넣은 화면의 버튼 줄) */
function headerActions(wrapper: Awaited<ReturnType<typeof mountView>>): HTMLElement {
  return wrapper.get('[data-testid="header-actions"]').element as HTMLElement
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
  unmountAll()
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
    const serviceUrl = [...document.querySelectorAll('#project-edit-form span.hp-fw--medium')].find(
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
    expect(wrapper.find('h1').text()).toBe('지역 판매량')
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
    expect(wrapper.find('h1').text()).toBe('판매량 대시보드')
  })

  it('담당자가 아니면 수정 버튼이 없고, 관리자는 있다', async () => {
    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    expect(editButton(await mountView(fetchFor()))).toBeUndefined()
    unmountAll()

    sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
    expect(editButton(await mountView(fetchFor()))).toBeDefined()
  })

  it('서비스 주소를 입력해야 삭제할 수 있고, 지우면 앱 만들기로 돌아간다', async () => {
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
    unmountAll()

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const other = await mountView(fetchFor())
    expect(other.text()).not.toContain('이관 · 삭제')
  })

  it('확인용 버전이 공개된 버전과 같아도 새 버전처럼 공개 요청 링크를 보여 준다', async () => {
    // 같은 버전으로도 공개 범위 · 사용 데이터를 바꾸려고 요청할 수 있습니다(S15P31A406-423).
    const same = await mountView(fetchFor())
    expect(same.find('a[href="/projects/3/publish"]').text()).toBe('전체 공개 요청하기')
    unmountAll()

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

  it('운영 중이면 제목 옆 접속 버튼으로 포털 본문에서 연다', async () => {
    const dashboard = headerActions(await mountView(fetchFor()))
    const open = dashboard.querySelector<HTMLAnchorElement>(
      'a[href="/apps/3/view?environment=live"]',
    )!
    expect(open.textContent).toContain('대시보드 접속하기')
    expect(open.target).toBe('')
    unmountAll()

    for (const type of ['FE_BE', 'FE_BE_DB'] as const) {
      const webApp = headerActions(await mountProject({ type }))
      expect(webApp.textContent).toContain('웹앱 접속하기')
      unmountAll()
    }
    expect(headerActions(await mountProject({ type: 'FE_ONLY' })).textContent).toContain(
      '대시보드 접속하기',
    )
  })

  it.each(['DEVELOPING', 'OPERATING'] as const)(
    '저장소가 있는 담당자는 %s 앱 상세에서 Codex 개발 안내로 이동할 수 있다',
    async (status) => {
      const wrapper = await mountProject({ status })

      const link = wrapper.find('a[href="/projects/3/repository"]')
      expect(link.text()).toBe('Codex에서 개발 이어가기')
      expect(router.resolve(link.attributes('href')!).name).toBe('project-repository')
      wrapper.unmount()
    },
  )

  it('관리자가 중단한 앱이면 담당자에게 중단 사유 · 할 일 · 삭제 예정일을 안내 상자로 보여 주고 고쳐서 다시 배포하게 한다', async () => {
    const wrapper = await mountProject({
      status: 'STOPPED',
      deployImageName: 'gscode/sales@sha256:1',
      developImageName: 'gscode/sales@sha256:1',
      stop: {
        stoppedAt: '2026-11-01T10:00:00+09:00',
        byAdmin: true,
        reason: '로그인 오류',
        disposeOn: '2027-01-30',
        redeployed: false,
      },
    })

    const notice = wrapper.get('.notice-box--warning')
    expect(notice.text()).toContain('관리자가 이 앱을 중단했습니다')
    expect(notice.text()).toContain('중단 사유 로그인 오류')
    expect(notice.text()).toContain('문제를 고친 뒤 확인용 배포를 합니다')
    expect(notice.text()).toContain('삭제 예정일 2027.01.30')
    const header = headerActions(wrapper).querySelector('a[href="/projects/3/dev-deploy"]')
    expect(header?.textContent?.trim()).toBe('고쳐서 다시 배포')
    // 중단 뒤 다시 배포하기 전에는 같은 버전이어도 공개 요청을 받지 않으므로(ERR-DEP-14) 내 앱 관리에도 두지 않습니다.
    expect(wrapper.find('a[href="/projects/3/publish"]').exists()).toBe(false)
  })

  it('중단된 앱을 코드 변경 없이 같은 버전으로 다시 배포했으면 공개 요청 버튼을 둔다', async () => {
    const wrapper = await mountProject({
      status: 'STOPPED',
      deployImageName: 'gscode/sales@sha256:1',
      developImageName: 'gscode/sales@sha256:1',
      stop: {
        stoppedAt: '2026-11-01T10:00:00+09:00',
        byAdmin: false,
        reason: null,
        disposeOn: '2027-01-30',
        redeployed: true,
      },
    })

    expect(
      headerActions(wrapper).querySelector('a[href="/projects/3/publish"]')?.textContent?.trim(),
    ).toBe('전체 공개 요청하기')
  })

  it('중단된 앱을 다시 배포해 확인용 주소가 떴으면 제목 옆에 전체 공개 요청 버튼을 둔다', async () => {
    const wrapper = await mountProject({
      status: 'STOPPED',
      deployImageName: 'gscode/sales@sha256:1',
      developImageName: 'gscode/sales@sha256:2',
      stop: {
        stoppedAt: '2026-11-01T10:00:00+09:00',
        byAdmin: false,
        reason: null,
        disposeOn: '2027-01-30',
        redeployed: true,
      },
    })

    expect(wrapper.get('.notice-box--warning').text()).toContain(
      '오래 쓰지 않아 이 앱을 중단했습니다',
    )
    expect(
      headerActions(wrapper).querySelector('a[href="/projects/3/publish"]')?.textContent?.trim(),
    ).toBe('전체 공개 요청하기')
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
    expect(wrapper.text()).not.toContain('운영 중지하기')
  })

  it('제목 옆 주 버튼과 내 앱 관리 버튼은 같은 일에 같은 아이콘을 글자 앞에 둔다', async () => {
    const wrapper = await mountProject({ status: 'DEVELOPING', deployImageName: null })
    const iconOf = (element: Element | null | undefined) => {
      const icon = element?.firstElementChild
      expect(icon?.classList.contains('x-icon')).toBe(true)
      expect(icon?.getAttribute('aria-hidden')).toBe('true')
      return icon?.getAttribute('data-icon')
    }

    const [header, manage] = wrapper
      .findAll('a[href="/projects/3/publish"]')
      .map((link) => iconOf(link.element))
    expect(header).toBe('send-01')
    expect(manage).toBe(header)
    for (const [selector, icon] of [
      ['a[href="/projects/3/repository"]', 'stars-01'],
      ['a[href="/projects/3/repository?client=claude"]', 'stars-01'],
      ['a[href="/projects/3/dev-deploy"]', 'rocket-01'],
    ] as const) {
      expect(iconOf(wrapper.find(selector).element)).toContain(icon)
    }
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
    unmountAll()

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
      expect(wrapper.text()).not.toContain('운영 중지하기')
      // 제목 옆에는 관리자 수정 버튼만 둡니다.
      const header = headerActions(wrapper)
      expect([...header.querySelectorAll('a, button')].map((el) => el.textContent?.trim())).toEqual(
        ['수정'],
      )
      unmountAll()
    }

    const repo = (await mountView(fetchFor())).find(
      'dd a[href="https://gitlab.example.com/gscode/sales-dashboard"]',
    )
    expect(repo.attributes('target')).toBe('_blank')
    expect(repo.text()).toContain('gscode/sales-dashboard')
  })

  it('확인용 배포를 마친 만드는 중 앱의 단계 배지를 확인용 배포 완료로 부른다', async () => {
    const devDeployed = await mountProject({ status: 'DEVELOPING', deployImageName: null })
    expect(devDeployed.find('.x-badge').text()).toBe('확인용 배포 완료')
    unmountAll()

    const before = await mountProject({
      status: 'DEVELOPING',
      deployImageName: null,
      developImageName: null,
    })
    expect(before.find('.x-badge').text()).toBe('만드는 중')
  })

  it('공개된 앱의 내 앱 관리에서 사유를 적어 운영 중지를 시작하고, 진행 중이면 안내하고 다시 누를 수 없게 한다', async () => {
    let stopping = false
    const stopBodies: unknown[] = []
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      if (String(input) === '/api/v1/projects/3/stop' && init?.method === 'POST') {
        stopBodies.push(JSON.parse(String(init.body)))
        stopping = true
        return jsonResponse(202, {
          data: { projectId: 3, eventId: 41, startedAt: '2026-11-03T10:00:00+09:00' },
        })
      }
      return jsonResponse(200, { data: { ...PROJECT, stopping } })
    })
    const wrapper = await mountView(fetchMock as unknown as ReturnType<typeof fetchFor>)

    const stopButton = wrapper.findAll('button').find((b) => b.text() === '운영 중지하기')!
    expect(stopButton.attributes('aria-disabled')).toBeUndefined()
    await stopButton.trigger('click')
    await flushPromises()

    const submit = document.querySelector<HTMLButtonElement>('button[form=app-stop-form]')!
    expect(document.body.textContent).toContain('판매량 대시보드의 운영을 중지할까요?')
    expect(submit.disabled).toBe(true)
    const reason = document.querySelector<HTMLTextAreaElement>('#app-stop-reason')!
    reason.value = '업무 종료'
    reason.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(submit.disabled).toBe(false)
    submit.click()
    await flushPromises()

    expect(stopBodies).toEqual([{ reason: '업무 종료' }])
    expect(wrapper.text()).toContain('운영을 중지하고 있습니다')
    const disabled = wrapper.findAll('button').find((b) => b.text() === '운영 중지하기')!
    expect(disabled.attributes('aria-disabled')).toBe('true')
    const noteId = disabled.attributes('aria-describedby')!
    expect(wrapper.find(`[id="${noteId}"]`).text()).toBe('운영 중지가 진행 중입니다')
  })

  it('운영 중지 중인 앱에 앱 DB가 있으면 앱 DB를 백업하는 중이라고 안내한다', async () => {
    const wrapper = await mountProject({
      stopping: true,
      appDatabase: {
        enabled: true,
        available: true,
        publicDatabase: false,
        migrationDurationMs: null,
        migrationWarning: null,
      },
    })

    const notice = wrapper
      .findAll('.notice-box')
      .find((n) => n.text().includes('운영을 중지하고 있습니다'))!
    expect(notice.text()).toContain(
      '서비스 주소를 닫고 앱 DB를 백업하는 중입니다. 끝나면 담당 현업자에게 알림을 보냅니다.',
    )
  })

  it('운영 중지 중인 앱에 앱 DB가 없으면 백업 이야기 없이 실행을 멈추는 중이라고 안내한다', async () => {
    const wrapper = await mountProject({
      stopping: true,
      appDatabase: {
        enabled: false,
        available: true,
        publicDatabase: false,
        migrationDurationMs: null,
        migrationWarning: null,
      },
    })

    const notice = wrapper
      .findAll('.notice-box')
      .find((n) => n.text().includes('운영을 중지하고 있습니다'))!
    expect(notice.text()).toContain(
      '서비스 주소를 닫고 실행을 멈추는 중입니다. 끝나면 담당 현업자에게 알림을 보냅니다.',
    )
    expect(notice.text()).not.toContain('백업')
  })

  it('운영 중지가 실패하면 창을 닫지 않고 서버 이유를 보여 준다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      if (String(input) === '/api/v1/projects/3/stop' && init?.method === 'POST') {
        return jsonResponse(502, {
          error: { code: 'ERR-COMMON-07', message: '외부 시스템 연동에 실패했습니다.' },
        })
      }
      return jsonResponse(200, { data: PROJECT })
    })
    const wrapper = await mountView(fetchMock as unknown as ReturnType<typeof fetchFor>)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '운영 중지하기')!
      .trigger('click')
    await flushPromises()
    const reason = document.querySelector<HTMLTextAreaElement>('#app-stop-reason')!
    reason.value = '업무 종료'
    reason.dispatchEvent(new Event('input'))
    await flushPromises()
    document.querySelector<HTMLButtonElement>('button[form=app-stop-form]')!.click()
    await flushPromises()

    expect(document.querySelector('[role=alert]')?.textContent).toContain(
      '외부 시스템 연동에 실패했습니다.',
    )
    expect(document.querySelector('button[form=app-stop-form]')).not.toBeNull()
  })

  it('담당자가 운영을 중지한 앱이면 중지 사유와 다시 배포해 공개 요청하는 할 일을 보여 준다', async () => {
    const wrapper = await mountProject({
      status: 'STOPPED',
      stop: {
        stoppedAt: '2026-11-01T10:00:00+09:00',
        byAdmin: false,
        byOwner: true,
        reason: '업무 종료',
        disposeOn: '2027-01-30',
        redeployed: false,
      },
    })

    const notice = wrapper.get('.notice-box--warning')
    expect(notice.text()).toContain('운영을 중지한 앱입니다')
    expect(notice.text()).toContain('중지 사유 업무 종료')
    expect(notice.text()).toContain('확인용 배포를 다시 합니다')
    expect(notice.text()).not.toContain('문제를 고친 뒤')
    const header = headerActions(wrapper).querySelector('a[href="/projects/3/dev-deploy"]')
    expect(header?.textContent?.trim()).toBe('다시 배포')
    expect(wrapper.text()).not.toContain('운영 중지하기')
  })

  it('오래 쓰지 않아 자동으로 중단한 앱이면 코드를 고치지 않고 다시 배포해 공개 요청하는 할 일을 보여 준다', async () => {
    const wrapper = await mountProject({
      status: 'STOPPED',
      stop: {
        stoppedAt: '2026-11-01T10:00:00+09:00',
        byAdmin: false,
        byOwner: false,
        reason: null,
        disposeOn: '2027-01-30',
        redeployed: false,
      },
    })

    const notice = wrapper.get('.notice-box--warning')
    expect(notice.text()).toContain('오래 쓰지 않아 이 앱을 중단했습니다')
    expect(notice.text()).toContain('코드를 고치지 않아도 됩니다. 확인용 배포를 다시 합니다.')
    expect(notice.text()).not.toContain('문제를 고친 뒤')
    const header = headerActions(wrapper).querySelector('a[href="/projects/3/dev-deploy"]')
    expect(header?.textContent?.trim()).toBe('다시 배포')
  })

  it('위치 표시 첫 항목은 제작자에게 앱 만들기, 다른 사람에게 앱 스토어로 둔다', async () => {
    const owner = await mountView(fetchFor())
    const ownerCrumb = owner.find('nav[aria-label="위치"] a')
    expect(ownerCrumb.text()).toBe('앱 만들기')
    expect(ownerCrumb.attributes('href')).toBe('/dashboard')
    owner.unmount()

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const visitor = await mountView(fetchFor())
    const visitorCrumb = visitor.find('nav[aria-label="위치"] a')
    expect(visitorCrumb.text()).toBe('앱 스토어')
    expect(visitorCrumb.attributes('href')).toBe('/apps')
  })

  describe('공개 심사 중이면', () => {
    const UNDER_REVIEW: Partial<ProjectDetail> = {
      status: 'DEVELOPING',
      deployImageName: null,
      pendingPublishRequest: {
        publishRequestId: 21,
        requesterId: 11,
        requestedAt: '2026-10-26T10:00:00+09:00',
      },
    }

    /** 앱 조회는 [projects]를 차례로(마지막 값은 계속) 돌려주고, 심사 회수(DEP-05)는 [cancel]을 돌려줍니다. */
    function reviewFetch(projects: Partial<ProjectDetail>[], cancel?: Response) {
      const queue = [...projects]
      return vi.fn<typeof fetch>(async (input, init) => {
        if (String(input) === '/api/v1/publish-requests/21/cancel' && init?.method === 'POST') {
          return cancel!
        }
        if (String(input) !== '/api/v1/projects/3') throw new Error(`예상하지 못한 호출: ${input}`)
        const overrides = queue.length > 1 ? queue.shift()! : queue[0]!
        return jsonResponse(200, { data: { ...PROJECT, ...overrides } })
      })
    }

    function withdrawButtons(wrapper: Awaited<ReturnType<typeof mountView>>) {
      return wrapper.findAll('button').filter((b) => b.text() === '심사 회수')
    }

    /** 확인 창(body로 순간이동)의 심사 회수 버튼 */
    function confirmButton(): HTMLButtonElement {
      const button = [
        ...document.querySelectorAll<HTMLButtonElement>('[role=alertdialog] button'),
      ].find((b) => b.textContent?.trim() === '심사 회수')
      if (!button) throw new Error('확인 창의 심사 회수 버튼이 없습니다.')
      return button
    }

    it('단계 배지를 승인 대기로 부르고, 운영 중인 앱의 업데이트 심사도 승인 대기다', async () => {
      const developing = await mountProject(UNDER_REVIEW)
      expect(developing.find('.x-badge').text()).toBe('승인 대기')
      unmountAll()

      const operating = await mountProject({
        pendingPublishRequest: UNDER_REVIEW.pendingPublishRequest!,
      })
      expect(operating.find('.x-badge').text()).toBe('승인 대기')
      unmountAll()

      // 중지된 앱은 요청이 남아 있어도 대시보드처럼 중지로 봅니다.
      const stopped = await mountProject({
        status: 'STOPPED',
        pendingPublishRequest: UNDER_REVIEW.pendingPublishRequest!,
      })
      expect(stopped.find('.x-badge').text()).toBe('중지')
    })

    it('요청자에게 공개 요청 대신 노란 심사 회수 버튼을 두고, 다시 배포는 이유와 함께 막는다', async () => {
      const wrapper = await mountProject(UNDER_REVIEW)

      expect(wrapper.find('a[href="/projects/3/publish"]').exists()).toBe(false)
      expect(wrapper.find('a[href="/projects/3/dev-deploy"]').exists()).toBe(false)
      const header = headerActions(wrapper)
      const buttons = withdrawButtons(wrapper)
      expect(buttons).toHaveLength(2)
      expect(header.contains(buttons[0]!.element)).toBe(true)
      for (const button of buttons) {
        expect(button.classes()).toContain('x-button--warning')
        expect(button.classes()).toContain('x-button--solid')
      }

      const redeploy = wrapper.findAll('button').find((b) => b.text() === '다시 배포')!
      expect(redeploy.attributes('aria-disabled')).toBe('true')
      const noteId = redeploy.attributes('aria-describedby')!
      expect(wrapper.find(`[id="${noteId}"]`).text()).toBe(
        '공개 심사 중에는 확인용 배포를 할 수 없습니다',
      )
    })

    it('심사 회수는 확인 창을 거쳐 요청을 취소하고, 앱을 다시 불러와 공개 요청을 다시 보낼 수 있게 한다', async () => {
      const fetchMock = reviewFetch(
        [UNDER_REVIEW, { ...UNDER_REVIEW, pendingPublishRequest: null }],
        jsonResponse(200, { data: { publishRequestId: 21, status: 'CANCELED' } }),
      )
      const wrapper = await mountView(fetchMock)

      await withdrawButtons(wrapper)[0]!.trigger('click')
      await flushPromises()
      expect(document.querySelector('[role=alertdialog]')?.textContent).toContain(
        '공개 심사를 회수할까요?',
      )
      expect(fetchMock).toHaveBeenCalledTimes(1)

      confirmButton().click()
      await flushPromises()

      expect(fetchMock).toHaveBeenCalledWith(
        '/api/v1/publish-requests/21/cancel',
        expect.objectContaining({ method: 'POST' }),
      )
      expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/projects/3', expect.anything())
      expect(document.querySelector('[role=alertdialog]')).toBeNull()
      expect(withdrawButtons(wrapper)).toHaveLength(0)
      expect(wrapper.find('.x-badge').text()).toBe('확인용 배포 완료')
      expect(headerActions(wrapper).querySelector('a[href="/projects/3/publish"]')).not.toBeNull()
      expect(wrapper.find('a[href="/projects/3/dev-deploy"]').text()).toBe('다시 배포')
    })

    it('회수하지 못하면 확인 창에 서버 이유를 보여 준다', async () => {
      const fetchMock = reviewFetch(
        [UNDER_REVIEW],
        jsonResponse(403, { error: { code: 'ERR-COMMON-03', message: '권한이 없습니다.' } }),
      )
      const wrapper = await mountView(fetchMock)

      await withdrawButtons(wrapper)[0]!.trigger('click')
      await flushPromises()
      confirmButton().click()
      await flushPromises()

      expect(document.querySelector('[role=alertdialog] [role=alert]')?.textContent).toBe(
        '권한이 없습니다.',
      )
      // 승인자가 먼저 판정한 경우(ERR-DEP-05)가 아니면 앱을 다시 부르지 않습니다.
      expect(fetchMock).toHaveBeenCalledTimes(2)
    })

    it('승인자가 먼저 판정했으면 이유를 보여 주고 앱을 다시 불러온다', async () => {
      const fetchMock = reviewFetch(
        [UNDER_REVIEW, { ...UNDER_REVIEW, status: 'OPERATING', pendingPublishRequest: null }],
        jsonResponse(409, {
          error: { code: 'ERR-DEP-05', message: '승인 전인 배포 요청만 취소할 수 있습니다.' },
        }),
      )
      const wrapper = await mountView(fetchMock)

      await withdrawButtons(wrapper)[0]!.trigger('click')
      await flushPromises()
      confirmButton().click()
      await flushPromises()

      expect(document.querySelector('[role=alertdialog] [role=alert]')?.textContent).toBe(
        '승인 전인 배포 요청만 취소할 수 있습니다.',
      )
      expect(wrapper.find('.x-badge').text()).toBe('운영 중')
    })

    it('요청자가 아니면 심사 회수 버튼을 두지 않는다', async () => {
      // 담당 현업자지만 요청자가 아닌 경우(제목 옆은 누를 수 없는 안내)
      const owner = await mountProject({
        ...UNDER_REVIEW,
        pendingPublishRequest: { ...UNDER_REVIEW.pendingPublishRequest!, requesterId: 12 },
      })
      expect(withdrawButtons(owner)).toHaveLength(0)
      expect(owner.find('a[href="/projects/3/publish"]').exists()).toBe(false)
      const notice = [...headerActions(owner).querySelectorAll('button')].find(
        (button) => button.textContent?.trim() !== '수정',
      )!
      expect(notice.textContent?.trim()).toBe('공개 심사 중입니다')
      expect(notice.disabled).toBe(true)
      unmountAll()

      for (const roles of [['DEVELOPER'], ['ADMIN']]) {
        sessionInfo.value = { memberId: '99', roles }
        const other = await mountProject(UNDER_REVIEW)
        expect(withdrawButtons(other)).toHaveLength(0)
        expect(other.find('.x-badge').text()).toBe('승인 대기')
        unmountAll()
      }
    })
  })

  // 앱 관리는 운영 관리로 옮겼습니다(S15P31A406-306). 관리자도 남의 앱은 앱 스토어 기준으로 보여 줍니다.
  describe('관리자가 남의 앱을 보면', () => {
    afterEach(() => vi.unstubAllEnvs())

    it('위치 표시 첫 항목을 앱 스토어로 두고, 지우면 운영 관리의 앱 관리로 돌아간다', async () => {
      vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
      sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
      const replace = vi.spyOn(router, 'replace')
      const wrapper = await mountView(fetchFor(undefined, new Response(null, { status: 204 })))
      const crumb = wrapper.find('nav[aria-label="위치"] a')
      expect(crumb.text()).toBe('앱 스토어')
      expect(editButton(wrapper)).toBeDefined()

      await openDeleteDialog(wrapper)
      await setDialogValue('#delete-confirmation', 'sales-dashboard')
      dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
      await flushPromises()
      // jsdom은 주소 이동을 하지 않으므로 포털 안 이동을 하지 않았는지로 확인합니다.
      expect(replace).not.toHaveBeenCalled()
      replace.mockRestore()
    })

    // 운영 관리 서비스 상세의 「앱 상세」 탭(S15P31A406-497)
    it('운영 관리 iframe 안이면 위치 표시를 두지 않고, 지우면 운영 관리에 알린다', async () => {
      vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
      sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
      const postMessage = vi.fn<Window['postMessage']>()
      const parent = vi.spyOn(window, 'parent', 'get').mockReturnValue({ postMessage } as never)
      // 포털 라우터의 가드(로그인 확인 · 새 탭 열기) 없이 같은 화면 목록으로 embed 주소를 엽니다.
      const embedRouter = createRouter({
        history: createMemoryHistory(),
        routes: router.options.routes,
      })
      await embedRouter.push('/embed/apps/3')
      const replace = vi.spyOn(embedRouter, 'replace')
      vi.stubGlobal('fetch', fetchFor(undefined, new Response(null, { status: 204 })))
      const wrapper = mount(AppDetailView, {
        props: { projectId: 3 },
        global: { plugins: [embedRouter] },
        attachTo: document.body,
      })
      mounted.push(wrapper)
      await flushPromises()
      expect(wrapper.find('nav[aria-label="위치"]').exists()).toBe(false)

      await openDeleteDialog(wrapper)
      await setDialogValue('#delete-confirmation', 'sales-dashboard')
      dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
      await flushPromises()
      expect(postMessage).toHaveBeenCalledWith(
        { type: 'gscode:app-deleted', projectId: 3 },
        'https://admin.example.invalid',
      )
      expect(replace).not.toHaveBeenCalled()
      replace.mockRestore()
      parent.mockRestore()
    })

    it('운영 관리 주소가 없으면 지운 뒤 앱 만들기로 돌아간다', async () => {
      vi.stubEnv('VITE_OPS_URL', '')
      sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
      const replace = vi.spyOn(router, 'replace')
      const wrapper = await mountView(fetchFor(undefined, new Response(null, { status: 204 })))

      await openDeleteDialog(wrapper)
      await setDialogValue('#delete-confirmation', 'sales-dashboard')
      dialogInput<HTMLFormElement>('#project-delete-form').dispatchEvent(new Event('submit'))
      await flushPromises()
      expect(replace).toHaveBeenCalledWith({ name: 'dashboard' })
      replace.mockRestore()
    })
  })

  it('환경 변수 카드는 담당 현업자와 관리자에게만 두고, 화면만 있는 앱은 API를 부르지 않는다', async () => {
    const fetchMock = fetchFor()
    const owner = await mountView(fetchMock)
    expect(owner.findAll('h3').map((h) => h.text())).toContain('환경 변수')
    expect(owner.text()).toContain('화면만 있는 앱은 환경 변수를 쓸 수 없습니다')
    expect(fetchMock.mock.calls.every(([input]) => !String(input).endsWith('/env'))).toBe(true)
    unmountAll()

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const visitor = await mountProject({ type: 'FE_BE' })
    expect(visitor.findAll('h3').map((h) => h.text())).not.toContain('환경 변수')
    unmountAll()

    sessionInfo.value = { memberId: '99', roles: ['ADMIN'] }
    const admin = await mountProject({ type: 'FE_BE' })
    expect(admin.findAll('h3').map((h) => h.text())).toContain('환경 변수')
    expect(admin.text()).toContain('담당 현업자만 바꿀 수 있습니다')
  })

  it('정보에 공개 범위를 두지 않고, 분류를 배지로 보여 준다', async () => {
    const wrapper = await mountView(fetchFor())

    expect(wrapper.findAll('dt').map((dt) => dt.text())).not.toContain('공개 범위')
    expect(wrapper.text()).not.toContain('사내 전체')
    expect(wrapper.find('.x-badge--neutral').text()).toBe('대시보드')
  })

  it('소개 카드 위에 진행 단계를 두고, 담당자가 아니면 확인용 주소를 빼고 보여 준다', async () => {
    const owner = await mountView(fetchFor())
    const titles = owner.findAll('h3').map((h3) => h3.text())
    expect(titles.indexOf('진행 단계')).toBeLessThan(titles.indexOf('소개'))
    expect(
      owner
        .find('ol[aria-label="앱 진행 단계"] a[href="https://sales-dashboard.dev.gscode.co.kr"]')
        .exists(),
    ).toBe(true)
    owner.unmount()

    sessionInfo.value = { memberId: '99', roles: ['DEVELOPER'] }
    const visitor = await mountView(fetchFor())
    const diagram = visitor.find('ol[aria-label="앱 진행 단계"]')
    expect(diagram.text()).toContain('운영 중')
    expect(diagram.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(false)
  })
})

describe('AppDetailView 확인용 배포 상태', () => {
  it('빌드 · 반영 중이면 앱을 다시 읽어 진행 단계를 바꾸고, 끝나면 멈춘다', async () => {
    vi.useFakeTimers()
    try {
      const responses: Partial<ProjectDetail>[] = [
        { latestDevDeployment: { deploymentId: '3-a', status: 'BUILDING' } },
        { latestDevDeployment: { deploymentId: '3-a', status: 'DEPLOYING' } },
        { latestDevDeployment: { deploymentId: '3-a', status: 'SUCCEEDED' } },
      ]
      const fetchMock = vi.fn<typeof fetch>(async () =>
        jsonResponse(200, { data: { ...PROJECT, ...responses.shift() } }),
      )
      const wrapper = await mountView(fetchMock as unknown as ReturnType<typeof fetchFor>)
      const devStep = () =>
        wrapper
          .findAll('ol[aria-label="앱 진행 단계"] li')
          .find((li) => li.text().includes('확인용 배포'))!
      expect(devStep().text()).toContain('빌드 중')

      await vi.advanceTimersByTimeAsync(3_000)
      expect(fetchMock).toHaveBeenCalledTimes(2)
      expect(devStep().text()).toContain('확인용 주소에 반영 중')
      // 상태가 바뀌었으니 다시 3초 뒤에 읽습니다.
      await vi.advanceTimersByTimeAsync(3_000)
      expect(fetchMock).toHaveBeenCalledTimes(3)
      expect(devStep().attributes('data-state')).toBe('done')

      await vi.advanceTimersByTimeAsync(60_000)
      expect(fetchMock).toHaveBeenCalledTimes(3)
      wrapper.unmount()
    } finally {
      vi.useRealTimers()
    }
  })

  it('화면을 떠나면 다시 읽지 않는다', async () => {
    vi.useFakeTimers()
    try {
      const fetchMock = vi.fn<typeof fetch>(async () =>
        jsonResponse(200, {
          data: { ...PROJECT, latestDevDeployment: { deploymentId: '3-a', status: 'BUILDING' } },
        }),
      )
      const wrapper = await mountView(fetchMock as unknown as ReturnType<typeof fetchFor>)
      wrapper.unmount()

      await vi.advanceTimersByTimeAsync(60_000)
      expect(fetchMock).toHaveBeenCalledTimes(1)
    } finally {
      vi.useRealTimers()
    }
  })
})
