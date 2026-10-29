import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import NewAppGuideDialog from '../components/project/NewAppGuideDialog.vue'
import { ApiError } from '../api/http'

vi.mock('../api/plugin', () => ({
  downloadStarter: vi.fn<(client: string, docker: boolean) => Promise<void>>(),
}))
import { downloadStarter } from '../api/plugin'

let wrapper: VueWrapper | undefined
async function openGuide() {
  wrapper = mount(NewAppGuideDialog, { props: { open: true }, attachTo: document.body })
  await flushPromises()
  return new DOMWrapper(document.body)
}
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.resetAllMocks()
  document.body.innerHTML = ''
})

describe('NewAppGuideDialog', () => {
  it('앱 설명을 넣으면 경로·명령어 없이 기획 시작 주소를 제공한다', async () => {
    const view = await openGuide()
    expect(view.find('a[href^="gscode://plan"]').exists()).toBe(false)
    await view.get('#gscode-app-idea').setValue('팀 매출 + 재고 & 현황')
    const link = view.get('a[href^="gscode://plan"]')
    const url = new URL(link.attributes('href') ?? '')
    expect(url.searchParams.get('idea')).toBe('팀 매출 + 재고 & 현황')
    expect(url.searchParams.get('saveOnly')).toBe('false')
    await view.get('input[type="checkbox"]').trigger('click')
    expect(
      new URL(view.get('a[href^="gscode://plan"]').attributes('href') ?? '').searchParams.get(
        'saveOnly',
      ),
    ).toBe('true')
    expect(view.find('#gscode-plugin-folder').exists()).toBe(false)
    expect(view.text()).toContain('Codex 데스크톱 앱')
    expect(view.text()).toContain('문구를 전송하면')
    expect(view.text()).toContain('Codex 앱과 Git이 없으면 다운로드·설치')
  })
  it('실행 요청을 연결 완료로 표현하지 않고 중복 클릭에 같은 요청 ID를 쓴다', async () => {
    const view = await openGuide()
    await view.get('#gscode-app-idea').setValue('매출 앱')
    const link = view.get('a[href^="gscode://plan"]')
    const original = link.attributes('href')
    await link.trigger('click.prevent')
    expect(view.get('[role="status"]').text()).toContain('열도록 요청')
    expect(view.text()).not.toContain('연결 완료')
    expect(link.attributes('href')).toBe(original)
    await view.get('#gscode-app-idea').setValue('새 매출 앱')
    expect(view.get('a[href^="gscode://plan"]').attributes('href')).not.toBe(original)
  })
  it('인증된 다운로드를 요청하고 설치 완료라고 단정하지 않는다', async () => {
    vi.mocked(downloadStarter).mockResolvedValue()
    const view = await openGuide()
    await view
      .findAll('button')
      .find((b) => b.text() === 'Codex 설치 파일 다운로드')!
      .trigger('click')
    await flushPromises()
    expect(view.text()).toContain('Install-GSCode-Codex.cmd')
    expect(downloadStarter).toHaveBeenCalledExactlyOnceWith('codex', false)
    expect(view.text()).not.toContain('Install-GSCode.cmd')
    expect(view.text()).not.toContain('설치 완료')
  })
  it('Claude 선택 시 전용 설치·실행 안내로 바꾸고 요청을 분리한다', async () => {
    const view = await openGuide()
    await view.get('#gscode-app-idea').setValue('매출 앱')
    const before = new URL(view.get('a[href^="gscode://plan"]').attributes('href')!)
    await view.get('a[href^="gscode://plan"]').trigger('click.prevent')
    await view
      .findAll('button')
      .find((b) => b.text() === 'Claude Code')!
      .trigger('click')
    const after = new URL(view.get('a[href^="gscode://plan"]').attributes('href')!)
    expect(after.searchParams.get('client')).toBe('claude')
    expect(after.searchParams.get('requestId')).not.toBe(before.searchParams.get('requestId'))
    expect(view.find('[role="status"]').exists()).toBe(false)
    expect(view.text()).toContain('Install-GSCode-Claude.cmd')
    expect(view.text()).toContain('Claude Code에서 기획 시작')
    expect(view.text()).toContain('Docker')
    expect(view.text()).not.toContain('Codex 앱과 Git')
    await view.findAll('input[type="checkbox"]')[1]!.trigger('click')
    await view
      .findAll('button')
      .find((b) => b.text() === 'Claude Code 설치 파일 다운로드')!
      .trigger('click')
    await flushPromises()
    expect(downloadStarter).toHaveBeenCalledWith('claude', true)
  })
  it('다운로드 실패는 서버 오류와 재시도 버튼으로 안내한다', async () => {
    vi.mocked(downloadStarter).mockRejectedValue(
      new ApiError(503, 'ERR-PLUGIN-02', '설치 파일 준비 중입니다.'),
    )
    const view = await openGuide()
    const button = view.findAll('button').find((b) => b.text() === 'Codex 설치 파일 다운로드')!
    await button.trigger('click')
    await flushPromises()
    expect(view.get('[role="alert"]').text()).toBe('설치 파일 준비 중입니다.')
    expect(button.attributes('disabled')).toBeUndefined()
  })
})
