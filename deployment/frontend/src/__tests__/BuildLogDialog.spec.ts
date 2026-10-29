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
import { h } from 'vue'

import BuildLogDialog from '../components/project/BuildLogDialog.vue'

const DEPLOYMENT_ID = '3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11'
const LOG_URL = `/api/v1/deployments/${DEPLOYMENT_ID}/logs`

let mounted: VueWrapper | undefined

afterEach(() => {
  mounted?.unmount()
  mounted = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function open(...responses: Response[]) {
  const fetchMock = vi.fn<typeof fetch>(async (input) => {
    if (String(input) !== LOG_URL) throw new Error(`예상하지 못한 호출: ${input}`)
    const next = responses.shift()
    if (!next) throw new Error('응답이 더 없습니다.')
    return next
  })
  vi.stubGlobal('fetch', fetchMock)
  mounted = mount(BuildLogDialog, {
    props: { deploymentId: DEPLOYMENT_ID },
    slots: { trigger: () => h('button', { type: 'button' }, '오류') },
    attachTo: document.body,
  })
  await mounted.get('button').trigger('click')
  await flushPromises()
  return { dialog: new DOMWrapper(document.body).get('[role="dialog"]'), fetchMock }
}

function buttonIn(dialog: Pick<DOMWrapper<Element>, 'findAll'>, label: string) {
  const button = dialog.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`${label} 버튼이 없습니다.`)
  return button
}

describe('BuildLogDialog', () => {
  it('창을 열면 빌드 로그를 받아 줄바꿈 그대로 보여 주고 맨 아래로 내린다', async () => {
    const scrollTop = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(900)
    const { dialog, fetchMock } = await open(
      json({
        data: {
          deploymentId: DEPLOYMENT_ID,
          buildNumber: 7,
          log: 'line1\nERROR 빌드 실패',
          truncated: false,
        },
      }),
    )

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(dialog.text()).toContain('빌드 로그')
    const log = dialog.get<HTMLPreElement>('[data-testid="build-log"]')
    expect(log.text()).toBe('line1\nERROR 빌드 실패')
    // 줄바꿈을 그대로 두고 넘치면 스크롤하는 로그 칸(white-space: pre, overflow: auto)입니다.
    expect(log.classes()).toContain('build-log__content')
    expect(log.element.scrollTop).toBe(900)
    expect(dialog.text()).not.toContain('뒷부분만')

    log.element.scrollTop = 0
    await buttonIn(dialog, '맨 아래로').trigger('click')
    expect(log.element.scrollTop).toBe(900)
    scrollTop.mockRestore()
  })

  it('로그가 길어 잘렸으면 뒷부분만 보여 준다고 알린다', async () => {
    const { dialog } = await open(
      json({
        data: { deploymentId: DEPLOYMENT_ID, buildNumber: 7, log: '...끝', truncated: true },
      }),
    )

    expect(dialog.text()).toContain('로그가 길어 뒷부분만 보여 줍니다.')
  })

  it('복사 버튼은 로그 전체를 클립보드에 넣는다', async () => {
    const writeText = vi.fn<(text: string) => Promise<void>>(async () => {})
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const { dialog } = await open(
      json({
        data: { deploymentId: DEPLOYMENT_ID, buildNumber: 7, log: 'a\nb', truncated: false },
      }),
    )

    await buttonIn(dialog, '복사').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('a\nb')
    expect(buttonIn(dialog, '복사했습니다').exists()).toBe(true)
  })

  it('받지 못하면 서버 메시지와 다시 시도 버튼을 보여 준다', async () => {
    const { dialog, fetchMock } = await open(
      json({ error: { code: 'ERR-DEP-01', message: '요청한 배포 요청을 찾을 수 없습니다.' } }, 404),
      json({
        data: { deploymentId: DEPLOYMENT_ID, buildNumber: 7, log: '다시 받음', truncated: false },
      }),
    )

    expect(dialog.get('[role="alert"]').text()).toBe('요청한 배포 요청을 찾을 수 없습니다.')
    await buttonIn(dialog, '다시 시도').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(dialog.get('[data-testid="build-log"]').text()).toBe('다시 받음')
  })
})
