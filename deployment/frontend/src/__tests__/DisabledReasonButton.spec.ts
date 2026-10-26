import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import DisabledReasonButton from '../components/common/DisabledReasonButton.vue'

let wrapper: VueWrapper | undefined

// 툴팁 위치를 잡는 Reka UI가 ResizeObserver를 쓰는데 jsdom에는 없습니다.
beforeEach(() => {
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  )
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

function mountButton() {
  wrapper = mount(DisabledReasonButton, {
    props: { reason: '확인용 배포 전입니다' },
    slots: { default: '대시보드 접속하기' },
    attachTo: document.body,
  })
  return wrapper.get('button')
}

const tooltip = () => document.body.querySelector('[data-slot="tooltip-content"]')

describe('DisabledReasonButton', () => {
  it('누를 수 없음을 aria-disabled로 알리고 이유는 글자로 늘 보이지 않게 버튼 설명에만 잇는다', () => {
    const button = mountButton()

    expect(button.text()).toBe('대시보드 접속하기')
    expect(button.attributes('aria-disabled')).toBe('true')
    // disabled면 마우스 · 키보드 이벤트를 받지 않아 툴팁이 뜨지 않습니다.
    expect(button.attributes('disabled')).toBeUndefined()
    const note = document.getElementById(button.attributes('aria-describedby')!)!
    expect(note.textContent).toBe('확인용 배포 전입니다')
    expect(note.classList).toContain('sr-only')
    expect(tooltip()).toBeNull()
  })

  it('마우스를 올리면 이유를 툴팁으로 보여 준다', async () => {
    const button = mountButton()

    // 마우스로 연 툴팁은 지연 타이머(0ms)가 지난 뒤 뜹니다.
    vi.useFakeTimers()
    await button.trigger('pointermove', { pointerType: 'mouse' })
    await vi.runAllTimersAsync()
    vi.useRealTimers()

    expect(tooltip()?.textContent).toContain('확인용 배포 전입니다')
  })

  it('키보드로 포커스하면 이유를 툴팁으로 보여 준다', async () => {
    const button = mountButton()
    const noteId = button.attributes('aria-describedby')

    await button.trigger('focus')
    await flushPromises()

    expect(tooltip()?.textContent).toContain('확인용 배포 전입니다')
    // 툴팁이 떠 있어도 화면 낭독기 설명은 숨긴 이유 글자에 그대로 이어져 있습니다.
    expect(button.attributes('aria-describedby')).toBe(noteId)
  })
})
