import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import DisabledReasonButton from '../components/common/DisabledReasonButton.vue'

let wrapper: VueWrapper | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
})

async function mountButton() {
  wrapper = mount(DisabledReasonButton, {
    props: { reason: '확인용 배포 전입니다' },
    slots: { default: '대시보드 접속하기' },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper.get('button')
}

/** x-tooltip은 body에 그리고, 숨길 때 display: none입니다. */
function visibleTooltip() {
  const tooltip = document.body.querySelector<HTMLElement>('[role="tooltip"]')
  return tooltip && tooltip.style.display !== 'none' ? tooltip : null
}

describe('DisabledReasonButton', () => {
  it('누를 수 없음을 aria-disabled로 알리고 이유는 글자로 늘 보이지 않게 버튼 설명에만 잇는다', async () => {
    const button = await mountButton()

    expect(button.text()).toBe('대시보드 접속하기')
    expect(button.attributes('aria-disabled')).toBe('true')
    // disabled면 마우스 · 키보드 이벤트를 받지 않아 툴팁이 뜨지 않습니다.
    expect(button.attributes('disabled')).toBeUndefined()
    const note = document.getElementById(button.attributes('aria-describedby')!)!
    expect(note.textContent).toBe('확인용 배포 전입니다')
    expect(note.classList).toContain('sr-only')
    expect(visibleTooltip()).toBeNull()
  })

  it('마우스를 올리면 이유를 툴팁으로 보여 준다', async () => {
    const button = await mountButton()

    // 툴팁은 버튼을 감싼 자리에 붙어 있습니다.
    button.element.parentElement!.dispatchEvent(new MouseEvent('mouseenter'))
    await flushPromises()

    expect(visibleTooltip()?.textContent).toContain('확인용 배포 전입니다')
  })

  it('키보드로 포커스하면 이유를 툴팁으로 보여 준다', async () => {
    const button = await mountButton()
    const noteId = button.attributes('aria-describedby')

    button.element.dispatchEvent(new FocusEvent('focusin', { bubbles: true }))
    await flushPromises()

    expect(visibleTooltip()?.textContent).toContain('확인용 배포 전입니다')
    // 툴팁이 떠 있어도 화면 낭독기 설명은 숨긴 이유 글자에 그대로 이어져 있습니다.
    expect(button.attributes('aria-describedby')).toBe(noteId)
  })
})
