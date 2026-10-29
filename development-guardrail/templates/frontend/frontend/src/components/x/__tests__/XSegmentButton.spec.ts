// x-segment-button: v-model, radiogroup 접근성, 화살표 키
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import XSegmentButton from '../XSegmentButton.vue'

const items = [
  { value: '7d', text: '7일' },
  { value: '30d', text: '30일', disabled: true },
  { value: '90d', text: '90일' },
]

function mountSegment(modelValue: unknown = '7d', extra: Record<string, unknown> = {}) {
  const wrapper = mount(XSegmentButton, {
    attachTo: document.body,
    props: {
      items,
      modelValue,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
      ...extra,
    },
  })
  return wrapper
}

describe('XSegmentButton', () => {
  it('radiogroup과 radio로 그리고 선택 항목에 aria-checked를 준다', () => {
    const wrapper = mountSegment()
    expect(wrapper.attributes('role')).toBe('radiogroup')
    const radios = wrapper.findAll('[role="radio"]')
    expect(radios.map((radio) => radio.attributes('aria-checked'))).toEqual([
      'true',
      'false',
      'false',
    ])
    expect(radios.map((radio) => radio.attributes('tabindex'))).toEqual(['0', '-1', '-1'])
    expect(wrapper.classes()).toContain('x-segment-button--border')
    wrapper.unmount()
  })

  it('누르면 v-model을 바꾸고 막힌 항목은 무시한다', async () => {
    const wrapper = mountSegment()
    await wrapper.findAll('[role="radio"]')[2]!.trigger('click')
    expect(wrapper.props('modelValue')).toBe('90d')
    expect(wrapper.emitted('change')).toEqual([['90d']])
    await wrapper.findAll('[role="radio"]')[1]!.trigger('click')
    expect(wrapper.props('modelValue')).toBe('90d')
    wrapper.unmount()
  })

  it('화살표 키로 막힌 항목을 건너뛰며 선택하고 포커스를 옮긴다', async () => {
    const wrapper = mountSegment()
    await wrapper.findAll('[role="radio"]')[0]!.trigger('keydown', { key: 'ArrowRight' })
    expect(wrapper.props('modelValue')).toBe('90d')
    expect(document.activeElement?.textContent?.trim()).toBe('90일')
    await wrapper.findAll('[role="radio"]')[2]!.trigger('keydown', { key: 'ArrowRight' })
    expect(wrapper.props('modelValue')).toBe('7d')
    wrapper.unmount()
  })

  it('item-text / item-value로 다른 키 이름을 읽는다', async () => {
    const wrapper = mount(XSegmentButton, {
      props: {
        items: [
          { id: 1, name: '하나' },
          { id: 2, name: '둘' },
        ],
        itemText: 'name',
        itemValue: 'id',
        modelValue: 2,
        shape: 'solid',
      },
    })
    expect(wrapper.findAll('[role="radio"]').map((radio) => radio.text())).toEqual(['하나', '둘'])
    expect(wrapper.findAll('[role="radio"]')[1]!.attributes('aria-checked')).toBe('true')
    await wrapper.findAll('[role="radio"]')[0]!.trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[1]])
  })
})
