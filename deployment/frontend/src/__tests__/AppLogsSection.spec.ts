// 이 컴포넌트 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'

import type { AppLogs } from '../api/appLogs'
import type { ProjectDetail } from '../api/project'
import AppLogsSection from '../components/project/AppLogsSection.vue'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 웹앱',
  domain: 'sales',
  type: 'FE_BE',
  category: 'DASHBOARD',
  description: null,
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 2, name: 'fullstack' },
  dataSources: [],
  repoUrl: 'gscode/sales',
  repoWebUrl: null,
  repoCloneUrl: null,
  serviceUrl: 'https://sales.gscode.co.kr',
  devServiceUrl: 'https://sales.dev.gscode.co.kr',
  deployImageName: 'harbor/sales@sha256:1',
  developImageName: 'harbor/sales@sha256:2',
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
}

function logs(overrides: Partial<AppLogs> = {}): AppLogs {
  return {
    projectId: 3,
    projectName: '판매량 웹앱',
    appType: 'FE_BE',
    env: 'DEV',
    imageName: 'harbor/sales@sha256:2',
    range: '24h',
    level: 'WARN',
    from: '2026-10-27T10:00:00+09:00',
    to: '2026-10-28T10:00:00+09:00',
    counts: { ERROR: 3, WARN: 1, INFO: 40, DEBUG: 0, TRACE: 0 },
    entries: [
      {
        level: 'ERROR',
        source: 'BE',
        logger: 'k.c.g.SalesService',
        message: '판매량을 읽지 못했습니다.',
        stackTrace: 'java.lang.IllegalStateException: boom\n\tat k.c.g.SalesService.load',
        count: 3,
        firstAt: '2026-10-28T09:00:00+09:00',
        lastAt: '2026-10-28T09:30:00+09:00',
      },
      {
        level: 'WARN',
        source: 'FE',
        logger: null,
        message: 'TypeError: data is undefined',
        stackTrace: null,
        count: 1,
        firstAt: '2026-10-28T09:10:00+09:00',
        lastAt: '2026-10-28T09:10:00+09:00',
      },
    ],
    scannedLines: 4,
    truncated: false,
    ...overrides,
  }
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

let mounted: VueWrapper | undefined

afterEach(() => {
  mounted?.unmount()
  mounted = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

async function mountSection(project: ProjectDetail, ...responses: Response[]) {
  const fetchMock = vi.fn<typeof fetch>(async () => {
    const next = responses.shift()
    if (!next) throw new Error('응답이 더 없습니다.')
    return next
  })
  vi.stubGlobal('fetch', fetchMock)
  mounted = mount(AppLogsSection, { props: { project }, attachTo: document.body })
  await flushPromises()
  return { wrapper: mounted, fetchMock }
}

function button(wrapper: Pick<DOMWrapper<Element>, 'findAll'>, label: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(label))
  if (!found) throw new Error(`${label} 버튼이 없습니다.`)
  return found
}

describe('AppLogsSection', () => {
  it('정적 앱은 API를 부르지 않고 안내만 보여 준다', async () => {
    const { wrapper, fetchMock } = await mountSection({ ...PROJECT, type: 'STATIC_WEBSITE' })

    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('정적 앱은 서버가 없어 로그가 없습니다.')
    expect(wrapper.findAll('button')).toHaveLength(0)
  })

  it('확인용 로그를 받아 중요도별 건수를 보여 주고, 공개를 고르면 공개 로그를 받는다', async () => {
    const { wrapper, fetchMock } = await mountSection(
      PROJECT,
      json({ data: logs() }),
      json({
        data: logs({ env: 'PROD', counts: { ERROR: 0, WARN: 0, INFO: 5, DEBUG: 2, TRACE: 0 } }),
      }),
    )

    expect(String(fetchMock.mock.calls[0]![0])).toBe(
      '/api/v1/projects/3/logs?env=DEV&range=24h&level=WARN&limit=100',
    )
    expect(button(wrapper, '확인용').attributes('aria-checked')).toBe('true')
    const counts = () => wrapper.findAll('[data-level]').map((item) => item.text())
    expect(counts()).toEqual(['오류 3', '경고 1', '정보 40'])
    expect(wrapper.text()).toContain('최근 24시간, 지금 배포된 이미지 기준입니다.')

    await button(wrapper, '공개').trigger('click')
    await flushPromises()
    expect(String(fetchMock.mock.calls[1]![0])).toContain('env=PROD')
    expect(counts()).toEqual(['오류 0', '경고 0', '정보 5', '디버그 2'])
  })

  it('배포하지 않은 환경은 API를 부르지 않고 안내한다', async () => {
    const { wrapper, fetchMock } = await mountSection(
      { ...PROJECT, status: 'DEVELOPING', deployImageName: null },
      json({ data: logs() }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(1)

    await button(wrapper, '공개').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('아직 이 환경에 배포하지 않았습니다.')
  })

  it('확인용 배포가 없으면 공개를 먼저 고른다', async () => {
    const { fetchMock } = await mountSection(
      { ...PROJECT, developImageName: null },
      json({ data: logs({ env: 'PROD' }) }),
    )
    expect(String(fetchMock.mock.calls[0]![0])).toContain('env=PROD')
  })

  it('상세 보기는 묶은 로그와 예외 스택을 창으로 보여 준다', async () => {
    const { wrapper } = await mountSection(PROJECT, json({ data: logs() }))

    await button(wrapper, '상세 보기').trigger('click')
    await flushPromises()
    const dialog = new DOMWrapper(document.body).get('[role="dialog"]')
    const entries = dialog.findAll('[data-testid="app-log-entry"]')
    expect(entries).toHaveLength(2)
    expect(entries[0]!.text()).toContain('오류')
    expect(entries[0]!.text()).toContain('×3')
    expect(entries[0]!.text()).toContain('10.28 09:30')
    expect(entries[0]!.get('pre').text()).toContain('IllegalStateException: boom')
    expect(entries[1]!.text()).toContain('TypeError: data is undefined')
    expect(entries[1]!.find('pre').exists()).toBe(false)
  })

  it('오류 · 경고가 없으면 창에 없다고 알리고 프롬프트 복사를 막는다', async () => {
    const { wrapper } = await mountSection(
      PROJECT,
      json({
        data: logs({ entries: [], counts: { ERROR: 0, WARN: 0, INFO: 3, DEBUG: 0, TRACE: 0 } }),
      }),
    )

    expect(button(wrapper, '프롬프트 복사').attributes('disabled')).toBeDefined()
    await button(wrapper, '상세 보기').trigger('click')
    await flushPromises()
    expect(new DOMWrapper(document.body).get('[role="dialog"]').text()).toContain(
      '오류 · 경고 로그가 없습니다.',
    )
  })

  it('프롬프트 복사는 앱 · 환경 · 로그와 수정 요청을 클립보드에 넣는다', async () => {
    const writeText = vi.fn<(text: string) => Promise<void>>(async () => {})
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const { wrapper } = await mountSection(PROJECT, json({ data: logs() }))

    await button(wrapper, '프롬프트 복사').trigger('click')
    await flushPromises()
    const prompt = writeText.mock.calls[0]![0]
    expect(prompt).toContain('판매량 웹앱')
    expect(prompt).toContain('확인용(DEV)')
    expect(prompt).toContain('harbor/sales@sha256:2')
    expect(prompt).toContain('판매량을 읽지 못했습니다.')
    expect(prompt).toContain('get_app_logs(projectId=3, env=DEV)')
    expect(button(wrapper, '복사했습니다').exists()).toBe(true)
  })

  it('받지 못하면 서버 메시지와 다시 시도 버튼을 보여 준다', async () => {
    const { wrapper, fetchMock } = await mountSection(
      PROJECT,
      json({ error: { code: 'ERR-LOG-03', message: '로그 저장소가 준비되지 않았습니다.' } }, 503),
      json({ data: logs() }),
    )

    expect(wrapper.get('[role="alert"]').text()).toBe('로그 저장소가 준비되지 않았습니다.')
    await button(wrapper, '다시 시도').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(wrapper.findAll('[data-level]')).toHaveLength(3)
  })
})
