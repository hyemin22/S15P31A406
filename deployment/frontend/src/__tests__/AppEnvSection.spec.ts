// 앱 상세의 환경 변수 카드(ENV-01 조회, ENV-02 바꾸기). 플랫폼 API는 fetch를 바꿔 흉내 냅니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { AppEnv } from '../api/appEnv'
import type { ProjectDetail } from '../api/project'
import AppEnvSection from '../components/project/AppEnvSection.vue'

const PROJECT = {
  projectId: 3,
  name: '판매 실적',
  type: 'FE_BE',
} as ProjectDetail

const ENV: AppEnv = {
  projectId: 3,
  variables: [
    {
      key: 'API_URL',
      value: 'https://api.example.com',
      secret: false,
      updatedAt: '2026-10-28T09:30:00+09:00',
    },
    { key: 'OPENAI_API_KEY', value: null, secret: true, updatedAt: '2026-10-27T18:05:00+09:00' },
  ],
  runningEnvs: ['DEV', 'PROD'],
  maxVariables: 50,
  maxValueBytes: 4096,
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** GET은 env를, PATCH는 patchResponse를 돌려줍니다. */
function fetchFor(env: AppEnv | Response = ENV, patchResponse?: () => Response) {
  return vi.fn<typeof fetch>(async (input, init) => {
    if (String(input) !== '/api/v1/projects/3/env') throw new Error(`예상하지 못한 호출: ${input}`)
    if (init?.method === 'PATCH') return patchResponse!()
    return env instanceof Response ? env : jsonResponse(200, { data: env })
  })
}

async function mountSection(
  fetchMock: ReturnType<typeof fetchFor>,
  props: { project?: ProjectDetail; editable?: boolean } = {},
) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AppEnvSection, {
    props: { project: props.project ?? PROJECT, editable: props.editable ?? true },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function patchBodies(fetchMock: ReturnType<typeof fetchFor>): unknown[] {
  return fetchMock.mock.calls
    .filter(([, init]) => init?.method === 'PATCH')
    .map(([, init]) => JSON.parse(String(init?.body)))
}

function button(wrapper: Awaited<ReturnType<typeof mountSection>>, label: string) {
  const found = wrapper
    .findAll('button')
    .find((b) => b.text() === label || b.attributes('aria-label') === label)
  if (!found) throw new Error(`${label} 버튼이 없습니다.`)
  return found
}

/** 다이얼로그는 body로 순간이동하므로 document에서 찾습니다. */
function dialogElement<T extends HTMLElement>(selector: string): T {
  const element = document.querySelector<T>(selector)
  if (!element) throw new Error(`${selector}가 없습니다.`)
  return element
}

async function setDialogValue(selector: string, value: string) {
  const element = dialogElement<HTMLInputElement | HTMLTextAreaElement>(selector)
  element.value = value
  element.dispatchEvent(new Event('input'))
  await flushPromises()
}

async function submitDialog() {
  dialogElement<HTMLFormElement>('#app-env-form').dispatchEvent(new Event('submit'))
  await flushPromises()
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('AppEnvSection', () => {
  it('일반 값은 보여 주고 비밀정보는 가린 채 비밀정보 배지를 붙인다', async () => {
    const wrapper = await mountSection(fetchFor())

    const rows = wrapper.findAll('tbody tr.x-table__row')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('API_URL')
    expect(rows[0]!.text()).toContain('https://api.example.com')
    expect(rows[0]!.text()).toContain('2026.10.28 09:30')
    expect(rows[1]!.text()).toContain('OPENAI_API_KEY')
    expect(rows[1]!.text()).toContain('••••••••')
    expect(rows[1]!.text()).toContain('비밀정보')
    expect(wrapper.text()).toContain('2 / 50개')
    expect(wrapper.text()).toContain('4,096바이트까지')
    expect(wrapper.text()).toContain(
      '저장하면 확인용 주소 · 공개 주소의 앱이 1~2분 안에 새 값으로 다시 시작됩니다.',
    )
    expect(wrapper.text()).toContain('공개 심사를 다시 받지 않아도')
    expect(wrapper.text()).toContain('AI 도구(MCP)로는 일반 값만 등록할 수 있습니다')
    expect(wrapper.text()).toContain('System.getenv("KEY")')
  })

  it('실행 중인 앱이 없으면 다음 확인용 배포부터 적용된다고 알린다', async () => {
    const wrapper = await mountSection(fetchFor({ ...ENV, variables: [], runningEnvs: [] }))

    expect(wrapper.text()).toContain('등록한 환경 변수가 없습니다.')
    expect(wrapper.text()).toContain('다음 확인용 배포부터 적용됩니다.')
  })

  it('화면만 있는 앱은 API를 부르지 않고 서버에서 부르라고 안내한다', async () => {
    const fetchMock = fetchFor()
    const wrapper = await mountSection(fetchMock, {
      project: { ...PROJECT, type: 'STATIC_WEBSITE' },
    })

    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('화면만 있는 앱은 환경 변수를 쓸 수 없습니다')
    expect(wrapper.text()).toContain('VITE_')
    expect(wrapper.find('table').exists()).toBe(false)
    expect(wrapper.findAll('button').some((b) => b.text() === '추가')).toBe(false)
  })

  it('비밀정보를 추가하면 값을 가린 칸으로 받고 ENV-02로 보낸다', async () => {
    const saved: AppEnv = {
      ...ENV,
      variables: [
        ...ENV.variables,
        { key: 'SLACK_TOKEN', value: null, secret: true, updatedAt: '2026-10-28T10:00:00+09:00' },
      ],
      runningEnvs: ['DEV'],
    }
    const fetchMock = fetchFor(ENV, () => jsonResponse(200, { data: saved }))
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, '추가').trigger('click')
    await flushPromises()
    dialogElement<HTMLButtonElement>('#env-secret').click()
    await flushPromises()
    expect(dialogElement<HTMLInputElement>('#env-value').type).toBe('password')
    await setDialogValue('#env-key', 'SLACK_TOKEN')
    await setDialogValue('#env-value', 'xoxb-1')
    await submitDialog()

    expect(patchBodies(fetchMock)).toEqual([
      { variables: [{ key: 'SLACK_TOKEN', value: 'xoxb-1', secret: true }] },
    ])
    expect(wrapper.findAll('tbody tr.x-table__row')).toHaveLength(3)
    expect(wrapper.text()).toContain('저장했습니다. 확인용 주소의 앱이 1~2분 안에')
    expect(document.querySelector('#app-env-form')).toBeNull()
  })

  it('이름 규칙에 맞지 않거나 플랫폼이 쓰는 이름이면 보내지 않고 이유를 보여 준다', async () => {
    const fetchMock = fetchFor()
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, '추가').trigger('click')
    await flushPromises()
    await setDialogValue('#env-value', 'v')
    await setDialogValue('#env-key', 'api_url')
    await submitDialog()
    expect(document.body.textContent).toContain('대문자로 시작하고 대문자·숫자·밑줄(_)만')

    await setDialogValue('#env-key', 'AWS_REGION')
    await submitDialog()
    expect(document.body.textContent).toContain(
      'AWS_로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다.',
    )

    await setDialogValue('#env-key', 'API_URL')
    await submitDialog()
    expect(document.body.textContent).toContain('이미 있는 이름입니다.')
    expect(patchBodies(fetchMock)).toEqual([])
  })

  it('비밀정보를 고칠 때는 값 칸을 비워 두고 새 값을 받아야 저장한다', async () => {
    const fetchMock = fetchFor(ENV, () => jsonResponse(200, { data: ENV }))
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, 'OPENAI_API_KEY 수정').trigger('click')
    await flushPromises()
    const value = dialogElement<HTMLInputElement>('#env-value')
    expect(value.value).toBe('')
    expect(value.type).toBe('password')
    // 이름은 고칠 수 없습니다.
    expect(document.querySelector('input#env-key')).toBeNull()

    await submitDialog()
    expect(document.body.textContent).toContain('새 값을 입력해 주세요.')
    expect(patchBodies(fetchMock)).toEqual([])

    await setDialogValue('#env-value', 'sk-new')
    await submitDialog()
    expect(patchBodies(fetchMock)).toEqual([
      { variables: [{ key: 'OPENAI_API_KEY', value: 'sk-new', secret: true }] },
    ])
  })

  it('일반 값을 고칠 때는 지금 값을 채워 둔다', async () => {
    const fetchMock = fetchFor(ENV, () => jsonResponse(200, { data: ENV }))
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, 'API_URL 수정').trigger('click')
    await flushPromises()
    expect(dialogElement<HTMLTextAreaElement>('#env-value').value).toBe('https://api.example.com')
    await setDialogValue('#env-value', 'https://api2.example.com')
    await submitDialog()

    expect(patchBodies(fetchMock)).toEqual([
      { variables: [{ key: 'API_URL', value: 'https://api2.example.com', secret: false }] },
    ])
  })

  it('삭제는 확인 창을 거쳐 delete로 보내고, 비밀정보는 되살릴 수 없다고 알린다', async () => {
    const fetchMock = fetchFor(ENV, () =>
      jsonResponse(200, { data: { ...ENV, variables: [ENV.variables[0]] } }),
    )
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, 'OPENAI_API_KEY 삭제').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('OPENAI_API_KEY을(를) 삭제할까요?')
    expect(document.body.textContent).toContain('비밀정보는 지우면 되살릴 수 없습니다.')
    dialogElement<HTMLButtonElement>('[data-env-delete-confirm]').click()
    await flushPromises()

    expect(patchBodies(fetchMock)).toEqual([
      { variables: [{ key: 'OPENAI_API_KEY', delete: true }] },
    ])
    expect(wrapper.findAll('tbody tr.x-table__row')).toHaveLength(1)
  })

  it('관리자는 목록만 보고 추가 · 수정 · 삭제 버튼이 없다', async () => {
    const wrapper = await mountSection(fetchFor(), { editable: false })

    expect(wrapper.findAll('tbody tr.x-table__row')).toHaveLength(2)
    expect(wrapper.text()).toContain('••••••••')
    expect(wrapper.findAll('button')).toHaveLength(0)
    expect(wrapper.text()).toContain('담당 현업자만 바꿀 수 있습니다.')
  })

  it('서버가 거절하면 메시지와 필드별 이유를 보여 주고 창을 닫지 않는다', async () => {
    const fetchMock = fetchFor(ENV, () =>
      jsonResponse(400, {
        error: {
          code: 'ERR-COMMON-01',
          message: '잘못된 요청입니다.',
          fields: [
            { field: 'variables[0].value', reason: '4096바이트 이하로 입력해 주세요.' },
            { field: 'variables', reason: '한 번에 바꿀 항목이 너무 많습니다.' },
          ],
        },
      }),
    )
    const wrapper = await mountSection(fetchMock)

    await button(wrapper, 'API_URL 수정').trigger('click')
    await flushPromises()
    await setDialogValue('#env-value', 'x')
    await submitDialog()

    const text = document.body.textContent ?? ''
    expect(text).toContain('잘못된 요청입니다.')
    expect(text).toContain('4096바이트 이하로 입력해 주세요.')
    expect(text).toContain('한 번에 바꿀 항목이 너무 많습니다.')
    expect(document.querySelector('#app-env-form')).not.toBeNull()
  })

  it('최대 개수를 채웠으면 추가 버튼을 누를 수 없고 이유를 알린다', async () => {
    const full = { ...ENV, maxVariables: 2 }
    const wrapper = await mountSection(fetchFor(full))

    expect(button(wrapper, '추가').attributes('aria-disabled')).toBe('true')
    expect(document.body.textContent).toContain('최대 2개까지 등록할 수 있습니다')
  })

  it('환경 변수 저장소가 없는 서버면 목록 대신 안내를 보여 준다', async () => {
    const wrapper = await mountSection(
      fetchFor(
        jsonResponse(503, {
          error: { code: 'ERR-ENV-04', message: '환경 변수 저장소를 쓸 수 없습니다.' },
        }),
      ),
    )

    expect(wrapper.text()).toContain('이 서버에는 환경 변수 저장소가 설정되지 않았습니다.')
    expect(wrapper.find('table').exists()).toBe(false)
    expect(wrapper.findAll('button')).toHaveLength(0)
  })

  it('다른 오류로 불러오지 못하면 서버 메시지를 보여 준다', async () => {
    const wrapper = await mountSection(
      fetchFor(
        jsonResponse(502, {
          error: { code: 'ERR-COMMON-07', message: '외부 시스템과 연결하지 못했습니다.' },
        }),
      ),
    )

    expect(wrapper.find('[role=alert]').text()).toBe('외부 시스템과 연결하지 못했습니다.')
  })
})
