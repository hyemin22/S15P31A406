import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import NewAppGuideDialog from '../components/project/NewAppGuideDialog.vue'
import { ApiError } from '../api/http'
import { listenForLaunchProgress } from '../lib/launchProgress'
import ReadinessCheck from '../components/project/ReadinessCheck.vue'
import AiClientSelector from '../components/project/AiClientSelector.vue'

vi.mock('../lib/launchProgress', async (original) => ({
  ...(await original<object>()),
  listenForLaunchProgress: vi.fn<typeof listenForLaunchProgress>(),
}))

vi.mock('../api/plugin', () => ({
  downloadInstaller: vi.fn<(onError?: (message: string) => void) => Promise<string>>(),
}))
import { downloadInstaller } from '../api/plugin'

let wrapper: VueWrapper | undefined
async function openGuide(
  withProgress = false,
  client: 'codex' | 'claude' = 'codex',
  withIdentity = true,
) {
  wrapper = mount(NewAppGuideDialog, { props: { open: true }, attachTo: document.body })
  await flushPromises()
  if (client === 'claude') {
    wrapper.findComponent(AiClientSelector).vm.$emit('update:modelValue', client)
    await flushPromises()
  }
  if (withProgress) {
    wrapper.findComponent(ReadinessCheck).vm.$emit('progress-support', true)
    await flushPromises()
  }
  if (withIdentity) {
    wrapper.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
  }
  return new DOMWrapper(document.body)
}
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  sessionStorage.clear()
  vi.unstubAllGlobals()
  vi.resetAllMocks()
  document.body.innerHTML = ''
})

describe('NewAppGuideDialog', () => {
  it('작성자 연결이 없거나 실패하면 기획 실행을 막고 성공 후에만 허용한다', async () => {
    const view = await openGuide(false, 'codex', false)
    const startControls = () =>
      view.findAll('a,button').filter((control) => control.text() === 'Codex에서 기획 시작')
    expect(startControls()).toHaveLength(1)
    expect(startControls()[0]!.attributes('disabled')).toBeDefined()
    await view.get('#gscode-app-idea').setValue('앱')
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    for (const status of ['failed', 'unsupported', 'idle']) {
      wrapper!.findComponent(ReadinessCheck).vm.$emit('identity-connection', status)
      await flushPromises()
      expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
      expect(startControls()).toHaveLength(1)
    }
    wrapper!.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(true)
    expect(startControls()).toHaveLength(1)
  })
  it.each(['codex', 'claude'] as const)(
    '%s 준비 취소는 현재 요청에 POST하고 종료 상태를 확인한다',
    async (client) => {
      const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 200 }))
      vi.stubGlobal('fetch', fetchMock)
      vi.mocked(listenForLaunchProgress).mockReturnValue(vi.fn<() => void>())
      const view = await openGuide(true, client)
      await view.get('#gscode-app-idea').setValue('취소할 앱')
      await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
      const args = vi.mocked(listenForLaunchProgress).mock.calls[0]!
      expect(args[1]).toBe(client)
      expect(args[2]).toBe(48731)
      await view
        .findAll('button')
        .find((button) => button.text() === '준비 취소')!
        .trigger('click')
      expect(fetchMock).toHaveBeenCalledWith(
        `http://127.0.0.1:${args[2]}/check/${args[0]}/cancel`,
        expect.objectContaining({ method: 'POST' }),
      )
      args[3]('cancelled')
      await flushPromises()
      expect(view.text()).toContain('준비를 취소했어요.')
    },
  )
  it.each(['codex', 'claude'] as const)(
    '%s 새로고침 복원은 같은 작업에 연결하고 실행 요청을 만들지 않는다',
    async (client) => {
      vi.mocked(listenForLaunchProgress).mockReturnValue(vi.fn<() => void>())
      const view = await openGuide(true, client)
      await view.get('#gscode-app-idea').setValue('복원할 앱')
      await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
      await flushPromises()
      const first = vi.mocked(listenForLaunchProgress).mock.calls[0]!
      wrapper!.unmount()
      wrapper = undefined
      document.body.innerHTML = ''
      await openGuide()
      const resumed = vi.mocked(listenForLaunchProgress).mock.calls[1]!
      expect(resumed[1]).toBe(client)
      expect(resumed.slice(0, 3)).toEqual(first.slice(0, 3))
      expect(resumed[5]).toBe(true)
      expect(document.body.textContent).toContain('준비 중')
    },
  )
  it('잘못된 저장 정보로 도우미를 실행하지 않는다', async () => {
    sessionStorage.setItem(
      'gscode.active-planning.v1',
      JSON.stringify({ idea: '앱', requestId: '../invalid', savedAt: Date.now() }),
    )
    await openGuide()
    expect(listenForLaunchProgress).not.toHaveBeenCalled()
  })
  it('지원 여부를 확인하기 전에는 기존 도우미가 받는 주소로 실행한다', async () => {
    const view = await openGuide()
    await view.get('#gscode-app-idea').setValue('매출 앱')
    const link = view.get('a[href^="gscode://plan"]')
    expect(new URL(link.attributes('href')!).searchParams.has('progressPort')).toBe(false)
    await link.trigger('click.prevent')
    expect(listenForLaunchProgress).not.toHaveBeenCalled()
    expect(view.get('[role="status"]').text()).toContain('앱 열기를 요청')
    expect(view.text()).not.toContain('Codex 준비 중')
  })
  it('모달 재진입은 지원 정보를 유지하고 도구 변경 시 다시 확인한다', async () => {
    const view = await openGuide(true)
    await view.get('#gscode-app-idea').setValue('매출 앱')
    expect(
      new URL(view.get('a[href^="gscode://plan"]').attributes('href')!).searchParams.has(
        'progressPort',
      ),
    ).toBe(true)
    await wrapper!.setProps({ open: false })
    await wrapper!.setProps({ open: true })
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    wrapper!.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    expect(
      new URL(view.get('a[href^="gscode://plan"]').attributes('href')!).searchParams.has(
        'progressPort',
      ),
    ).toBe(true)
    wrapper!.findComponent(ReadinessCheck).vm.$emit('progress-support', true)
    await flushPromises()
    wrapper!.findComponent(AiClientSelector).vm.$emit('update:modelValue', 'claude')
    await flushPromises()
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    wrapper!.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    expect(
      new URL(view.get('a[href^="gscode://plan"]').attributes('href')!).searchParams.has(
        'progressPort',
      ),
    ).toBe(false)
  })
  it('시작 실패는 존재하지 않는 안내창 대신 실행 권한·재설치를 안내한다', async () => {
    vi.mocked(listenForLaunchProgress).mockReturnValue(vi.fn<() => void>())
    const view = await openGuide(true)
    await view.get('#gscode-app-idea').setValue('매출 앱')
    await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
    vi.mocked(listenForLaunchProgress).mock.calls[0]![3]('startFailed')
    await flushPromises()
    expect(view.get('[role="alert"]').text()).toContain('실행 권한')
    expect(view.get('[role="alert"]').text()).not.toContain('안내창의 원인')
    expect(view.text()).toContain('다시 시도')
  })
  it('중복 실행을 막고 모달을 닫아도 진행 상태 조회를 유지한다', async () => {
    const stop = vi.fn<() => void>()
    vi.mocked(listenForLaunchProgress).mockReturnValue(stop)
    const view = await openGuide(true)
    await view.get('#gscode-app-idea').setValue('매출 앱')
    await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
    expect(view.text()).toContain('Codex 준비 중')
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    expect(
      view
        .findAll('button')
        .find((button) => button.text().includes('Codex 준비 중'))!
        .attributes('disabled'),
    ).toBeDefined()
    expect(listenForLaunchProgress).toHaveBeenCalledOnce()
    const onState = vi.mocked(listenForLaunchProgress).mock.calls[0]![3]
    onState('connecting')
    await flushPromises()
    expect(view.get('[role="status"]').text()).toContain('인증과 연결 동의')
    onState('failed')
    await flushPromises()
    expect(view.get('[role="alert"]').text()).toContain('도우미 안내창')
    expect(view.text()).toContain('다시 시도')
    expect(stop).toHaveBeenCalledOnce()
    await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
    await wrapper!.setProps({ open: false })
    expect(stop).toHaveBeenCalledTimes(1)
  })
  it('설치 안내는 기획 입력보다 먼저 나오고 접을 수 있다', async () => {
    const view = await openGuide()
    const installation = view.get('details')
    expect(installation.get('summary').text()).toBe('1. GSCode 설치하기')
    expect(installation.attributes('open')).toBeDefined()
    expect(view.text().indexOf('1. GSCode 설치하기')).toBeLessThan(
      view.text().indexOf('만들고 싶은 앱'),
    )
    expect(installation.text()).toContain('설치 여부 확인')
    expect(installation.find('[role="combobox"]').exists()).toBe(false)
    expect(installation.find('input[type="checkbox"]').exists()).toBe(false)
    expect(installation.findAll('dt').map((item) => item.text())).toEqual([
      'Git',
      'Codex',
      'Claude',
      'WSL2',
      'Docker',
    ])
    expect(view.find('.x-segment-button').exists()).toBe(false)
    expect(view.get('[role="combobox"]').attributes('aria-label')).toBe('기획에 사용할 AI')
  })
  it('앱 설명을 넣으면 경로·명령어 없이 기획 시작 주소를 제공한다', async () => {
    const view = await openGuide()
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    await view.get('#gscode-app-idea').setValue('팀 매출 + 재고 & 현황')
    const link = view.get('a[href^="gscode://plan"]')
    const url = new URL(link.attributes('href') ?? '')
    expect(url.searchParams.get('idea')).toBe('팀 매출 + 재고 & 현황')
    expect(url.searchParams.get('saveOnly')).toBe('false')
    expect(view.text()).not.toContain('기획만 저장')
    expect(view.find('#gscode-plugin-folder').exists()).toBe(false)
    expect(view.text()).toContain('Codex 데스크톱 앱')
    expect(view.text()).toContain('문구를 전송하면')
    expect(view.text()).not.toContain('시작 도우미를 처음 한 번만 실행해 주세요')
  })
  it('실행 요청을 연결 완료로 표현하지 않고 중복 클릭에 같은 요청 ID를 쓴다', async () => {
    const view = await openGuide(true)
    await view.get('#gscode-app-idea').setValue('매출 앱')
    const link = view.get('a[href^="gscode://plan"]')
    const original = link.attributes('href')
    await link.trigger('click.prevent')
    expect(view.get('[role="status"]').text()).toContain('열도록 요청')
    expect(view.text()).not.toContain('연결 완료')
    expect(link.attributes('href')).toBe(original)
    vi.mocked(listenForLaunchProgress).mock.calls[0]![3]('requested')
    await flushPromises()
    await view.get('#gscode-app-idea').setValue('새 매출 앱')
    expect(view.get('a[href^="gscode://plan"]').attributes('href')).not.toBe(original)
  })
  it('인증된 다운로드를 요청하고 설치 완료라고 단정하지 않는다', async () => {
    const installerFilename = 'GSCode-Setup-1.1.13--fixture-download-ticket.exe'
    vi.mocked(downloadInstaller).mockResolvedValue(installerFilename)
    const view = await openGuide()
    await view
      .findAll('button')
      .find((b) => b.text() === 'GSCode 설치 프로그램 다운로드')!
      .trigger('click')
    await flushPromises()
    expect(view.get('[role="status"]').text()).toContain('GSCode 설치 파일을 실행해 주세요')
    expect(view.text()).not.toContain(installerFilename)
    expect(downloadInstaller).toHaveBeenCalledExactlyOnceWith(expect.any(Function))
    expect(view.text()).not.toContain('Install-GSCode.cmd')
    expect(view.text()).not.toContain('설치 완료')
    expect(view.get('[role="status"]').text()).toContain('아래에서 설치 여부를 확인해 주세요')
  })
  it('브라우저 전송의 늦은 실패도 표시하고 새 요청은 이전 오류에 영향받지 않는다', async () => {
    vi.mocked(downloadInstaller).mockResolvedValue('GSCode-Setup.exe')
    const view = await openGuide()
    const button = view.findAll('button').find((b) => b.text() === 'GSCode 설치 프로그램 다운로드')!
    await button.trigger('click')
    await flushPromises()
    const oldError = vi.mocked(downloadInstaller).mock.calls[0]?.[0]
    oldError?.('다운로드 주소가 만료됐어요.')
    await flushPromises()
    expect(view.get('[role="alert"]').text()).toBe('다운로드 주소가 만료됐어요.')
    expect(view.find('[role="status"]').exists()).toBe(false)
    await button.trigger('click')
    await flushPromises()
    oldError?.('이전 요청 오류')
    await flushPromises()
    expect(view.find('[role="alert"]').exists()).toBe(false)
    expect(view.get('[role="status"]').text()).toContain('GSCode 설치 파일을 실행해 주세요')
  })
  it('기획할 AI를 바꿔도 공통 설치 파일을 유지하고 실행 요청만 분리한다', async () => {
    vi.mocked(downloadInstaller).mockResolvedValue('GSCode-Setup.exe')
    const view = await openGuide()
    await view
      .findAll('button')
      .find((b) => b.text() === 'GSCode 설치 프로그램 다운로드')!
      .trigger('click')
    await flushPromises()
    await view.get('#gscode-app-idea').setValue('매출 앱')
    const before = new URL(view.get('a[href^="gscode://plan"]').attributes('href')!)
    await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
    wrapper!.findComponent(AiClientSelector).vm.$emit('update:modelValue', 'claude')
    await flushPromises()
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    wrapper!.findComponent(ReadinessCheck).vm.$emit('identity-connection', 'connected')
    await flushPromises()
    const after = new URL(view.get('a[href^="gscode://plan"]').attributes('href')!)
    expect(after.searchParams.get('client')).toBe('claude')
    expect(after.searchParams.get('requestId')).not.toBe(before.searchParams.get('requestId'))
    expect(view.find('.new-app__notice').exists()).toBe(false)
    expect(view.get('[role="status"]').text()).toContain('GSCode 설치 파일을 실행해 주세요')
    expect(view.text()).toContain('Claude Code에서 기획 시작')
    expect(view.text()).toContain('Docker')
    expect(view.text()).not.toContain('설치하기.cmd')
    await view
      .findAll('button')
      .find((b) => b.text() === 'GSCode 설치 프로그램 다운로드')!
      .trigger('click')
    await flushPromises()
    expect(downloadInstaller).toHaveBeenLastCalledWith(expect.any(Function))
  })
  it('다운로드 실패는 서버 오류와 재시도 버튼으로 안내한다', async () => {
    vi.mocked(downloadInstaller).mockRejectedValue(
      new ApiError(503, 'ERR-PLUGIN-02', '설치 파일 준비 중입니다.'),
    )
    const view = await openGuide()
    const button = view.findAll('button').find((b) => b.text() === 'GSCode 설치 프로그램 다운로드')!
    await button.trigger('click')
    await flushPromises()
    expect(view.get('[role="alert"]').text()).toBe('설치 파일 준비 중입니다.')
    expect(button.attributes('disabled')).toBeUndefined()
  })
})
