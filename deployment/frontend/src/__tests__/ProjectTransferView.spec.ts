// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ProjectDetail } from '../api/project'
import type { Template } from '../api/template'
import router from '../router'
import ProjectTransferView from '../views/ProjectTransferView.vue'

const SOURCE: ProjectDetail = {
  projectId: 3,
  name: '유류 재고',
  domain: 'oil-stock',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: '재고 현황',
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: 'gscode-apps/oil-stock-20261001090000',
  repoWebUrl: 'https://gitlab.example.com/gscode-apps/oil-stock-20261001090000',
  repoCloneUrl: 'https://gitlab.example.com/gscode-apps/oil-stock-20261001090000.git',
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

const TEMPLATES: Template[] = [
  { templateId: 1, name: 'frontend', description: null },
  { templateId: 2, name: 'fullstack', description: null },
]

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function fetchFor(transfer: Response = jsonResponse(201, { data: { ...SOURCE, projectId: 9 } })) {
  return vi.fn<typeof fetch>(async (input) => {
    const url = new URL(String(input), 'https://localhost')
    if (url.pathname === '/api/v1/projects/3') return jsonResponse(200, { data: SOURCE })
    if (url.pathname === '/api/v1/templates') return jsonResponse(200, { data: TEMPLATES })
    if (url.pathname === '/api/v1/projects/domain-check') {
      const domain = url.searchParams.get('domain')!
      return jsonResponse(200, {
        data: {
          domain,
          available: domain !== 'taken',
          reason: domain === 'taken' ? 'DUPLICATED' : null,
          serviceUrl: `https://${domain}.gscode.co.kr`,
          devServiceUrl: `https://${domain}.dev.gscode.co.kr`,
        },
      })
    }
    if (url.pathname === '/api/v1/projects/3/transfer') return transfer
    throw new Error(`예상하지 못한 호출: ${input}`)
  })
}

async function mountView(fetchMock: ReturnType<typeof fetchFor>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(ProjectTransferView, {
    props: { projectId: 3 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

async function typeDomain(wrapper: Awaited<ReturnType<typeof mountView>>, domain: string) {
  await wrapper.find('#app-domain').setValue(domain)
  await vi.advanceTimersByTimeAsync(400)
  await flushPromises()
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('ProjectTransferView', () => {
  it('제목 위에 앱 만들기 › 앱 이름 › 프로젝트 이관 위치를 보여 준다', async () => {
    const wrapper = await mountView(fetchFor())

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['앱 만들기', '/dashboard'],
      ['유류 재고', '/apps/3'],
    ])
    expect(nav.text()).toBe('앱 만들기유류 재고프로젝트 이관')
  })

  it('입력란 설명은 라벨 옆이 아니라 라벨 아래 줄에 두고 입력란과 잇는다', async () => {
    const wrapper = await mountView(fetchFor())

    for (const [id, label, help] of [
      ['app-name', '앱 이름', '앱 스토어와 앱 만들기에 보이는 이름입니다'],
      ['app-domain', '서비스 주소', '만든 뒤에는 바꿀 수 없습니다'],
    ] as const) {
      expect(wrapper.find(`label[for=${id}]`).text()).toBe(label)
      // 설명은 입력란 아래 도움말(x-text-field helper-text)이고, 입력란이 그 도움말을 설명으로 잇습니다.
      const helpId = wrapper.find(`#${id}`).attributes('aria-describedby')
      expect(wrapper.find(`[id="${helpId}"]`).text()).toBe(help)
    }
  })

  it('지금 값으로 채우고, 지금 서비스 주소는 확인하지 않고 그대로 쓸 수 있다', async () => {
    const fetchMock = fetchFor()
    const wrapper = await mountView(fetchMock)

    expect((wrapper.find('#app-name').element as HTMLInputElement).value).toBe('유류 재고')
    expect((wrapper.find('#app-domain').element as HTMLInputElement).value).toBe('oil-stock')
    expect(wrapper.find('#app-domain-status').text()).toBe('지금 서비스 주소를 그대로 씁니다.')
    expect((wrapper.find('#template-1').element as HTMLInputElement).checked).toBe(true)
    expect(wrapper.text()).toContain('지금 운영 중인 앱입니다')
    // 이관은 이전 앱의 앱 DB 데이터를 옮기지 않고 지우므로 미리 알린다(S15P31A406-526).
    expect(wrapper.text()).toContain(
      '앱 DB에 저장한 데이터와 중단 백업은 새 프로젝트로 옮기지 않고',
    )
    expect(fetchMock.mock.calls.map(([input]) => String(input))).not.toContain(
      '/api/v1/projects/domain-check?domain=oil-stock',
    )
    expect(wrapper.find('button[type=submit]').attributes('disabled')).toBeUndefined()
  })

  it('새 서비스 주소와 배포 방식으로 이관하고 새 프로젝트로 이동한다', async () => {
    const fetchMock = fetchFor()
    const replace = vi.spyOn(router, 'replace')
    const wrapper = await mountView(fetchMock)

    await typeDomain(wrapper, 'taken')
    expect(wrapper.find('button[type=submit]').attributes('disabled')).toBeDefined()
    await typeDomain(wrapper, 'oil-admin')
    await wrapper.find('#app-name').setValue('유류 재고 관리')
    await wrapper.find('#category-ETC').trigger('click')
    await wrapper.find('#template-2').trigger('click')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    const [, init] = fetchMock.mock.calls.find(([input]) => String(input).endsWith('/transfer'))!
    expect(JSON.parse(String(init?.body))).toEqual({
      name: '유류 재고 관리',
      domain: 'oil-admin',
      type: 'FE_BE',
      category: 'ETC',
      description: '재고 현황',
      templateId: 2,
    })
    expect(replace).toHaveBeenCalledWith({ name: 'app-detail', params: { projectId: 9 } })
    replace.mockRestore()
  })

  it('지금 템플릿은 분류를 바꿔도 그대로 둔다', async () => {
    const wrapper = await mountView(fetchFor())

    await wrapper.find('#category-ETC').trigger('click')

    expect((wrapper.find('#template-1').element as HTMLInputElement).checked).toBe(true)
  })

  it('공개 심사 중이라 거절되면 서버 메시지를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchFor(
        jsonResponse(409, {
          error: {
            code: 'ERR-PROJ-07',
            message:
              '승인 대기 중인 공개 요청이 있어 삭제하거나 이관할 수 없습니다. 요청을 먼저 취소해 주세요.',
          },
        }),
      ),
    )

    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toContain('요청을 먼저 취소해 주세요')
  })
})
