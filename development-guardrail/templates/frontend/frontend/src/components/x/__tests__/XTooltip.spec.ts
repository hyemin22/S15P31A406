// x-tooltip: 대상 id에 연결, 마우스·포커스로 표시, Esc로 숨김
import { describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import XTooltip from '../XTooltip.vue'

describe('XTooltip', () => {
  it('대상에 aria-describedby를 잇고 hover·focus 때만 보인다', async () => {
    const Host = defineComponent({
      setup: () => () =>
        h('div', [
          h(
            'button',
            { id: 'tooltip-target', type: 'button', 'aria-describedby': 'other' },
            '저장',
          ),
          h(XTooltip, {
            targetId: 'tooltip-target',
            content: '변경 사항을 저장합니다.',
            direction: 'bottom-end',
          }),
        ]),
    })
    const wrapper = mount(Host, { attachTo: document.body })
    await nextTick()
    const target = document.getElementById('tooltip-target')!
    const tooltip = document.querySelector<HTMLElement>('[role="tooltip"]')!
    expect(tooltip.textContent).toContain('변경 사항을 저장합니다.')
    expect(tooltip.classList.contains('x-tooltip')).toBe(true)
    expect(target.getAttribute('aria-describedby')).toBe(`other ${tooltip.id}`)
    expect(tooltip.style.display).toBe('none')

    target.dispatchEvent(new MouseEvent('mouseenter'))
    await nextTick()
    expect(tooltip.style.display).toBe('')
    expect(tooltip.style.transform).toBe('translate(-100%, 0)')

    target.dispatchEvent(new MouseEvent('mouseleave'))
    await nextTick()
    expect(tooltip.style.display).toBe('none')

    target.dispatchEvent(new FocusEvent('focusin'))
    await nextTick()
    expect(tooltip.style.display).toBe('')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await nextTick()
    expect(tooltip.style.display).toBe('none')

    wrapper.unmount()
    expect(target.isConnected).toBe(false)
    expect(document.querySelector('[role="tooltip"]')).toBeNull()
  })
})
