import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import ReadinessCheck from '../components/project/ReadinessCheck.vue'
import { listenForReadiness, type ReadinessReport } from '../lib/readiness'

vi.mock('../lib/readiness', async (original) => ({
  ...(await original<object>()),
  listenForReadiness: vi.fn<typeof listenForReadiness>(),
}))
afterEach(() => vi.resetAllMocks())
const result: ReadinessReport = {
  checkedAt: new Date().toISOString(),
  tools: {
    codexDesktop: 'detected',
    claudeDesktop: 'notDetected',
    git: 'detected',
    wsl: 'detected',
    docker: 'unknown',
  },
}

describe('도우미 설치 확인', () => {
  it('사용자 연결 실패와 프로그램 설치 결과를 따로 표시한다', async () => {
    vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex' } })
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    vi.mocked(listenForReadiness).mock.lastCall![2]({ ...result, identityConnection: 'failed' })
    await flushPromises()
    expect(wrapper.findAll('.x-badge--success')).toHaveLength(3)
    expect(wrapper.get('[role="alert"]').text()).toContain('Git 작성자 정보를 연결하지 못했어요')
    expect(wrapper.emitted('identity-connection')!.slice(-1)[0]).toEqual(['failed'])
    wrapper.unmount()
  })
  it('공통 설치 안내는 두 AI와 공통 도구의 실제 확인 결과를 함께 표시한다', async () => {
    vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex', allTools: true } })
    expect(wrapper.findAll('dt').map((item) => item.text())).toEqual([
      'Git',
      'Codex',
      'Claude',
      'WSL2',
      'Docker',
    ])
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    vi.mocked(listenForReadiness).mock.lastCall![2](result)
    await flushPromises()
    expect(wrapper.findAll('.x-badge--success')).toHaveLength(3)
    expect(wrapper.findAll('.x-badge--error')).toHaveLength(1)
    expect(wrapper.findAll('.x-badge--neutral')).toHaveLength(1)
    wrapper.unmount()
  })
  it('확인된 응답의 진행 지원 여부만 부모에게 알린다', async () => {
    vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex' } })
    for (const supported of [undefined, true]) {
      await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
      expect(wrapper.emitted('progress-support')!.slice(-1)[0]).toEqual([false])
      expect(wrapper.emitted('identity-connection')!.slice(-1)[0]).toEqual(['idle'])
      vi.mocked(listenForReadiness).mock.lastCall![2]({
        ...result,
        supportsPlanProgress: supported,
        identityConnection: 'connected',
      })
      await flushPromises()
      expect(wrapper.emitted('progress-support')!.slice(-1)[0]).toEqual([supported === true])
      expect(wrapper.emitted('identity-connection')!.slice(-1)[0]).toEqual(['connected'])
    }
    wrapper.unmount()
  })
  it('확인 버튼으로 도우미를 요청하고 자동 결과를 탭별 색상으로 표시한다', async () => {
    const stop = vi.fn<() => void>()
    vi.mocked(listenForReadiness).mockReturnValue(stop)
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex' } })
    expect(wrapper.find('input[type="file"]').exists()).toBe(false)
    expect(wrapper.findAll('.x-badge--neutral')).toHaveLength(4)
    expect(wrapper.findAll('dt').map((item) => item.text())).toEqual([
      'Codex',
      'Git',
      'WSL2',
      'Docker',
    ])
    const link = wrapper.get('a[href^="gscode://check"]')
    expect(new URL(link.attributes('href')!).searchParams.get('client')).toBe('codex')
    expect(new URL(link.attributes('href')!).searchParams.get('port')).toBe('48731')
    await link.trigger('click.prevent')
    expect(wrapper.text()).toContain('설치 확인 중')
    vi.mocked(listenForReadiness).mock.calls[0]![2](result)
    await flushPromises()
    expect(wrapper.findAll('.x-badge--success')).toHaveLength(3)
    expect(stop).toHaveBeenCalledOnce()
    await wrapper.setProps({ client: 'claude' })
    expect(wrapper.emitted('identity-connection')!.slice(-1)[0]).toEqual(['idle'])
    expect(wrapper.findAll('dt').map((item) => item.text())).toEqual([
      'Claude',
      'Git',
      'WSL2',
      'Docker',
    ])
    expect(wrapper.findAll('.x-badge--error')).toHaveLength(1)
    expect(wrapper.findAll('.x-badge--neutral')).toHaveLength(1)
    wrapper.unmount()
  })
  it.each(['codex', 'claude'] as const)(
    '%s는 독립 CLI 상태와 관계없이 데스크톱 앱의 설치 상태를 표시한다',
    async (client) => {
      vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
      const wrapper = mount(ReadinessCheck, { props: { client } })
      for (const [cli, desktop, color] of [
        ['notDetected', 'detected', 'success'],
        ['detected', 'notDetected', 'error'],
        ['unknown', 'detected', 'success'],
        ['detected', 'unknown', 'neutral'],
        ['detected', 'detected', 'success'],
      ] as const) {
        await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
        const calls = vi.mocked(listenForReadiness).mock.calls
        calls[calls.length - 1]![2]({
          ...result,
          tools: { ...result.tools, [`${client}Cli`]: cli, [`${client}Desktop`]: desktop },
        })
        await flushPromises()
        expect(wrapper.findAll('dd')[0]!.find(`.x-badge--${color}`).exists()).toBe(true)
        expect(wrapper.findAll('dt')).toHaveLength(4)
      }
      wrapper.unmount()
    },
  )
  it.each([
    ['detected', 'success'],
    ['notDetected', 'error'],
    ['unknown', 'neutral'],
  ] as const)('WSL2 상태 %s를 별도 항목에 표시한다', async (status, color) => {
    vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex', allTools: true } })
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    vi.mocked(listenForReadiness).mock.lastCall![2]({
      ...result,
      tools: { ...result.tools, wsl: status },
    })
    await flushPromises()
    const row = wrapper.findAll('dt').findIndex((item) => item.text() === 'WSL2')
    expect(wrapper.findAll('dd')[row]!.find(`.x-badge--${color}`).exists()).toBe(true)
    wrapper.unmount()
  })
  it('응답이 없으면 성공으로 표시하지 않고 도우미 준비·재시도를 안내한다', async () => {
    vi.mocked(listenForReadiness).mockReturnValue(vi.fn())
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex' } })
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    vi.mocked(listenForReadiness).mock.calls[0]![3]()
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('응답을 받지 못했어요')
    expect(wrapper.findAll('.x-badge--success')).toHaveLength(0)
    wrapper.unmount()
  })
  it('탭 전환·화면 종료에서 대기 채널을 정리한다', async () => {
    const stop = vi.fn<() => void>()
    vi.mocked(listenForReadiness).mockReturnValue(stop)
    const wrapper = mount(ReadinessCheck, { props: { client: 'codex' } })
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    await wrapper.setProps({ client: 'claude' })
    expect(stop).toHaveBeenCalledOnce()
    await wrapper.get('a[href^="gscode://check"]').trigger('click.prevent')
    wrapper.unmount()
    expect(stop).toHaveBeenCalledTimes(2)
  })
})
