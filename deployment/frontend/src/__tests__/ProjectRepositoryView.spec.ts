// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ProjectDetail, ProjectRepository } from '../api/project'
import router from '../router'
import ProjectRepositoryView from '../views/ProjectRepositoryView.vue'
import ReadinessCheck from '../components/project/ReadinessCheck.vue'

const REPO_PATH = 'gscode-apps/oil-stock-20261021143005'

const PROJECT: ProjectDetail = {
  projectId: 7,
  name: '유류 재고',
  domain: 'oil-stock',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: null,
  status: 'DEVELOPING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: REPO_PATH,
  repoWebUrl: `https://gitlab.example.com/${REPO_PATH}`,
  repoCloneUrl: `https://gitlab.example.com/${REPO_PATH}.git`,
  serviceUrl: 'https://oil-stock.gscode.co.kr',
  devServiceUrl: 'https://oil-stock.dev.gscode.co.kr',
  deployImageName: null,
  developImageName: null,
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
}

/** 저장소를 프로젝트와 함께 만들기 전에 등록한 프로젝트 */
const LEGACY: ProjectDetail = { ...PROJECT, repoUrl: null, repoWebUrl: null, repoCloneUrl: null }

const REPOSITORY: ProjectRepository = {
  projectId: 7,
  repoUrl: REPO_PATH,
  webUrl: `https://gitlab.example.com/${REPO_PATH}`,
  httpCloneUrl: `https://gitlab.example.com/${REPO_PATH}.git`,
  defaultBranch: 'main',
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function fetchFor(options: { project?: ProjectDetail; fork?: Response }) {
  return vi.fn<typeof fetch>(async (input) => {
    const url = String(input)
    if (url === '/api/v1/projects/7') return jsonResponse(200, { data: options.project ?? PROJECT })
    if (url === '/api/v1/projects/7/repository/fork') return options.fork!
    throw new Error(`예상하지 못한 호출: ${url}`)
  })
}

async function mountView(fetchMock: ReturnType<typeof fetchFor>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(ProjectRepositoryView, {
    props: { projectId: 7 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function button(wrapper: Awaited<ReturnType<typeof mountView>>, text: string) {
  const found = wrapper.findAll('button').find((b) => b.text().includes(text))
  if (!found) throw new Error(`${text} 버튼이 없습니다.`)
  return found
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('ProjectRepositoryView', () => {
  it('함께 만든 저장소의 클론 주소로 Codex 시작 프롬프트를 보여 준다', async () => {
    const wrapper = await mountView(fetchFor({}))

    expect(wrapper.find('h1').text()).toBe('Codex로 시작')
    expect(wrapper.text()).toContain(
      `https://gitlab.example.com/${REPO_PATH}.git 저장소를 클론하고`,
    )
    // 템플릿에 있는 파일과 명령만 가리키고, 코드를 고치기 전에 회사 규칙을 조회하게 한다
    expect(wrapper.text()).toContain('저장소 루트의 AGENTS.md를 먼저 읽어 줘')
    expect(wrapper.text()).toContain('코드를 고치기 전에 get_rules로 회사 규칙을 확인하고')
    expect(wrapper.text()).toContain('README.md의 「커밋 전에」 검사')
    expect(wrapper.text()).not.toContain('gscode:check')
    expect(wrapper.text()).toContain(`git clone https://gitlab.example.com/${REPO_PATH}.git`)
    expect(wrapper.text()).toContain('GitLab 초대를 수락한 뒤')
    expect(wrapper.findAll('a[href="/apps/7"]').map((link) => link.text())).toContain(
      '프로젝트로 이동',
    )
    expect(wrapper.find('a[href="/projects/7/dev-deploy"]').exists()).toBe(false)
  })

  it('제목 위에 앱 만들기 › 앱 이름 › 현재 화면 위치를 보여 준다', async () => {
    const wrapper = await mountView(fetchFor({}))

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['앱 만들기', '/dashboard'],
      ['유류 재고', '/apps/7'],
    ])
    expect(nav.text()).toBe('앱 만들기유류 재고Codex로 시작')
  })

  it('앱을 찾지 못하면 위치 표시에 앱 만들기만 잇는다', async () => {
    const wrapper = await mountView(
      vi.fn<typeof fetch>(async () =>
        jsonResponse(404, { error: { code: 'ERR-PROJ-01', message: '프로젝트가 없습니다.' } }),
      ),
    )

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => link.text())).toEqual(['앱 만들기'])
    expect(nav.text()).toBe('앱 만들기앱을 찾을 수 없습니다')
  })

  it('개발 이어가기는 저장소 주소·토큰 없이 프로젝트 번호만 전달한다', async () => {
    const wrapper = await mountView(fetchFor({}))
    expect(wrapper.find('a[href^="gscode://project"]').exists()).toBe(false)
    wrapper.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'failed')
    await flushPromises()
    expect(wrapper.find('a[href^="gscode://project"]').exists()).toBe(false)
    wrapper.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    const link = wrapper.get('a[href="gscode://project?projectId=7"]')
    expect(link.text()).toContain('개발 이어가기')
    await link.trigger('click.prevent')
    expect(wrapper.get('[role="status"]').text()).toContain('실행을 요청')
  })

  it('Claude로 개발을 전환하면 별도 실행 URI와 안내를 제공한다', async () => {
    const wrapper = await mountView(fetchFor({}))
    wrapper.findComponent({ name: 'AiClientSelector' }).vm.$emit('update:modelValue', 'claude')
    await flushPromises()
    wrapper.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    expect(wrapper.get('a[href="gscode://project?projectId=7&client=claude"]').text()).toContain(
      'Claude Code에서 개발 이어가기',
    )
    expect(wrapper.text()).toContain('GSCode 설치 프로그램 다운로드')
    expect(wrapper.text()).not.toContain('설치하기.cmd')
    expect(wrapper.find('h1').text()).toBe('Claude Code로 시작')
    wrapper.findComponent({ name: 'AiClientSelector' }).vm.$emit('update:modelValue', 'codex')
    await flushPromises()
    expect(wrapper.find('a[href^="gscode://project"]').exists()).toBe(false)
    wrapper.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    expect(wrapper.find('a[href="gscode://project?projectId=7"]').exists()).toBe(true)
  })
  it('기존 저장소를 연결하는 입력은 없다', async () => {
    const wrapper = await mountView(fetchFor({ project: LEGACY }))

    expect(wrapper.find('#repo-url').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('이미 저장소가 있으면')
  })

  it('저장소가 없는 프로젝트는 템플릿으로 저장소를 만들 수 있다', async () => {
    const fetchMock = fetchFor({ project: LEGACY, fork: jsonResponse(201, { data: REPOSITORY }) })
    const wrapper = await mountView(fetchMock)

    expect(wrapper.find('h1').text()).toBe('저장소 생성')
    expect(wrapper.text()).toContain('「frontend」 템플릿')
    await button(wrapper, '저장소 만들기').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/7/repository/fork',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(wrapper.find('h1').text()).toBe('Codex로 시작')
    expect(wrapper.text()).toContain(`git clone https://gitlab.example.com/${REPO_PATH}.git`)
  })

  it('저장소를 만들지 못하면 서버 메시지를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchFor({
        project: LEGACY,
        fork: jsonResponse(502, {
          error: { code: 'ERR-COMMON-07', message: '외부 시스템 연동에 실패했습니다.' },
        }),
      }),
    )

    await button(wrapper, '저장소 만들기').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('외부 시스템 연동에 실패했습니다.')
    expect(wrapper.find('h1').text()).toBe('저장소 생성')
  })
})
