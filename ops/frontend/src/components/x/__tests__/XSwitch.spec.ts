// x-switch: role="switch", 즉시 반영, labeled 크기·글자, disabled
import { describe, expect, it } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XSwitch from '../XSwitch.vue'

function withModel(props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(XSwitch, {
    props: {
      ...props,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
    },
  })
  return wrapper
}

describe('XSwitch', () => {
  it('누르면 값을 뒤집고 aria-checked와 change를 바꾼다', async () => {
    const wrapper = withModel({ modelValue: false, text: '알림' })
    const button = wrapper.get('[role="switch"]')
    expect(button.attributes('aria-checked')).toBe('false')
    expect(wrapper.get('.x-switch__text').text()).toBe('알림')
    await button.trigger('click')
    expect(wrapper.props('modelValue')).toBe(true)
    expect(button.attributes('aria-checked')).toBe('true')
    expect(wrapper.emitted('change')).toEqual([[true]])
  })

  it('labeled면 xlarge로 그리고 ON/OFF 글자를 바꿀 수 있다', () => {
    const wrapper = mount(XSwitch, {
      props: { modelValue: true, labeled: true, msgOnLabel: '사용' },
    })
    expect(wrapper.classes()).toContain('x-switch--xlarge')
    expect(wrapper.get('.x-switch__label').text()).toBe('사용')
  })

  it('disabled면 누를 수 없다', async () => {
    const wrapper = withModel({ modelValue: false, disabled: true })
    const button = wrapper.get('[role="switch"]')
    expect(button.attributes('disabled')).toBeDefined()
    await button.trigger('click')
    expect(wrapper.props('modelValue')).toBe(false)
    expect(wrapper.classes()).toContain('x-switch--disabled')
  })
})
