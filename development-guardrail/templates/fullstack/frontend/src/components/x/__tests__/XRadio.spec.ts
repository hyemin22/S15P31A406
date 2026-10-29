// x-radio, x-radio-field: 선택, toggle 해제, readonly·disabled, radiogroup·설명
import { afterEach, describe, expect, it } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XRadio from '../XRadio.vue'
import XRadioField from '../XRadioField.vue'

function withModel<T>(component: T, props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(component as any, {
    // jsdom은 문서에 붙은 input에서만 click 뒤 change를 보냅니다.
    attachTo: document.body,
    props: {
      ...props,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
    },
  })
  return wrapper
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('XRadio', () => {
  it('누르면 value를 모델에 넣고, toggle이면 다시 눌러 푼다', async () => {
    const wrapper = withModel(XRadio, {
      modelValue: undefined,
      value: 'A',
      text: '에이',
      toggle: true,
    })
    const input = wrapper.get('input').element as HTMLInputElement
    input.click()
    await wrapper.vm.$nextTick()
    expect(wrapper.props('modelValue')).toBe('A')
    expect(wrapper.get('.x-radio').classes()).toContain('x-radio--checked')
    input.click()
    await wrapper.vm.$nextTick()
    expect(wrapper.props('modelValue')).toBeUndefined()
    expect(input.checked).toBe(false)
  })

  it('readonly면 선택이 바뀌지 않는다', async () => {
    const wrapper = withModel(XRadio, { modelValue: undefined, value: 'A', readonly: true })
    ;(wrapper.get('input').element as HTMLInputElement).click()
    await wrapper.vm.$nextTick()
    expect(wrapper.props('modelValue')).toBeUndefined()
  })
})

describe('XRadioField', () => {
  const items = [
    { value: 'frontend', text: '정적 앱', description: 'Vue 화면만 있는 앱' },
    { value: 'fullstack', text: '풀스택', description: '화면 + API + DB' },
    { value: 'legacy', text: '이전 형식', disabled: true },
  ]

  it('radiogroup으로 묶고 같은 name을 주며 설명과 disabled 항목을 보인다', () => {
    const wrapper = mount(XRadioField, { props: { items, vertical: true } })
    expect(wrapper.get('[role="radiogroup"]').classes()).toContain('x-radio-field__group--vertical')
    const inputs = wrapper.findAll('input[type="radio"]')
    const names = new Set(inputs.map((input) => input.attributes('name')))
    expect(names.size).toBe(1)
    expect(wrapper.findAll('.x-radio__description').map((node) => node.text())).toEqual([
      'Vue 화면만 있는 앱',
      '화면 + API + DB',
    ])
    expect(inputs[0]!.attributes('aria-describedby')).toBeDefined()
    expect(inputs[2]!.attributes('disabled')).toBeDefined()
  })

  it('고른 값을 모델에 넣고 change를 보낸다', async () => {
    const wrapper = withModel(XRadioField, { modelValue: 'frontend', items })
    const inputs = wrapper.findAll('input')
    expect((inputs[0]!.element as HTMLInputElement).checked).toBe(true)
    await inputs[1]!.setValue(true)
    expect(wrapper.props('modelValue')).toBe('fullstack')
    expect(wrapper.emitted('change')).toEqual([['fullstack']])
  })

  it('readonly·disabled를 모든 항목에 넘긴다', async () => {
    const readonly = withModel(XRadioField, { modelValue: 'frontend', items, readonly: true })
    ;(readonly.findAll('input')[1]!.element as HTMLInputElement).click()
    await readonly.vm.$nextTick()
    expect(readonly.props('modelValue')).toBe('frontend')
    expect(readonly.get('[role="radiogroup"]').attributes('aria-readonly')).toBe('true')
    const disabled = mount(XRadioField, { props: { items, disabled: true } })
    expect(
      disabled.findAll('input').every((input) => input.attributes('disabled') !== undefined),
    ).toBe(true)
  })
})
