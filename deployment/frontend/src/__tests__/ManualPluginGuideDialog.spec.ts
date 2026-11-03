import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ManualPluginGuideDialog from '../components/project/ManualPluginGuideDialog.vue'
import AiClientSelector from '../components/project/AiClientSelector.vue'

let wrapper: VueWrapper | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

async function openGuide() {
  const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined)
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  wrapper = mount(ManualPluginGuideDialog, { props: { open: true }, attachTo: document.body })
  await flushPromises()
  return { view: new DOMWrapper(document.body), writeText }
}

describe('ManualPluginGuideDialog', () => {
  it('폴더 주소를 입력하기 전에는 미완성 설치 명령어를 복사할 수 없다', async () => {
    const { view, writeText } = await openGuide()
    const copy = view.get('button[aria-label="설치 목록 등록 명령어 복사"]')

    expect(copy.attributes('disabled')).toBeDefined()
    await copy.trigger('click')
    expect(writeText).not.toHaveBeenCalled()
  })

  it.each([
    ['"C:\\GSCode files\\plugins"', "'C:\\GSCode files\\plugins'"],
    ["C:\\team's files\\plugins", "'C:\\team''s files\\plugins'"],
  ])('입력한 폴더 주소 %s를 PowerShell 인자로 인용해서 복사한다', async (path, quoted) => {
    const { view, writeText } = await openGuide()
    await view.get('#gscode-plugin-folder').setValue(path)
    await view.get('button[aria-label="설치 목록 등록 명령어 복사"]').trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenLastCalledWith(`codex plugin marketplace add ${quoted}`)
    expect(view.get('button[aria-label="설치 목록 등록 명령어 복사"]').text()).toContain('복사됨')

    await view.get('#gscode-plugin-folder').setValue('C:\\another\\plugins')
    expect(view.get('button[aria-label="설치 목록 등록 명령어 복사"]').text()).toBe('복사')
  })

  it('선택한 도구의 설치 명령과 다음 단계를 각각 복사한다', async () => {
    const { view, writeText } = await openGuide()
    await view.get('#gscode-plugin-folder').setValue('C:\\GSCode\\plugins')
    await view.get('button[aria-label="Codex 플러그인 목록 열기 문구 복사"]').trigger('click')
    expect(writeText).toHaveBeenLastCalledWith('/plugins')

    wrapper!.findComponent(AiClientSelector).vm.$emit('update:modelValue', 'claude')
    await flushPromises()
    expect(view.find('button[aria-label="Codex 플러그인 목록 열기 문구 복사"]').exists()).toBe(
      false,
    )
    await view.get('button[aria-label="설치 목록 등록 명령어 복사"]').trigger('click')
    expect(writeText).toHaveBeenLastCalledWith(
      "claude plugin marketplace add 'C:\\GSCode\\plugins'",
    )
    await view.get('button[aria-label="Claude Code 설치 명령어 복사"]').trigger('click')
    expect(writeText).toHaveBeenLastCalledWith('claude plugin install gscode@gscode')
  })

  it('사용자가 적은 앱 설명을 포함한 시작 문구를 복사한다', async () => {
    const { view, writeText } = await openGuide()
    await view.get('#gscode-manual-app-idea').setValue('팀별 재고 현황을 확인하는 앱')
    await view.get('button[aria-label="기획 시작 문구 복사"]').trigger('click')

    expect(writeText).toHaveBeenLastCalledWith(
      expect.stringContaining('만들고 싶은 앱: 팀별 재고 현황을 확인하는 앱'),
    )
    await view.get('#gscode-manual-app-idea').setValue(' ')
    expect(
      view.get('button[aria-label="기획 시작 문구 복사"]').attributes('disabled'),
    ).toBeDefined()
  })

  it('클립보드 접근이 거절되면 수동 복사 방법을 알리고 성공으로 표시하지 않는다', async () => {
    const { view, writeText } = await openGuide()
    writeText.mockRejectedValueOnce(new Error('clipboard denied'))
    await view.get('button[aria-label="기획 시작 문구 복사"]').trigger('click')
    await flushPromises()

    expect(view.get('[role="alert"]').text()).toContain('Ctrl+C')
    expect(view.get('button[aria-label="기획 시작 문구 복사"]').text()).toBe('복사')
  })
})
