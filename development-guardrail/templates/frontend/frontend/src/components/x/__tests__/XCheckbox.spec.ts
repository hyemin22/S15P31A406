// x-checkbox, x-checkbox-field: v-model, true/false-value, indeterminate, readonly·disabled, 그룹
import { describe, expect, it } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XCheckbox from '../XCheckbox.vue'
import XCheckboxField from '../XCheckboxField.vue'

function withModel<T>(component: T, props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(component as any, {
    props: {
      ...props,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
    },
  })
  return wrapper
}

describe('XCheckbox', () => {
  it('체크하면 true-value, 풀면 false-value를 넣는다', async () => {
    const wrapper = withModel(XCheckbox, {
      modelValue: 'N',
      trueValue: 'Y',
      falseValue: 'N',
      text: '사용',
    })
    const input = wrapper.get('input')
    expect(wrapper.get('label').text()).toBe('사용')
    await input.setValue(true)
    expect(wrapper.props('modelValue')).toBe('Y')
    expect(wrapper.get('.x-checkbox').classes()).toContain('x-checkbox--checked')
    await input.setValue(false)
    expect(wrapper.props('modelValue')).toBe('N')
    expect(wrapper.emitted('change')).toEqual([['Y'], ['N']])
  })

  it('indeterminate와 circle 모양을 그린다', () => {
    const wrapper = mount(XCheckbox, { props: { indeterminate: true, shape: 'circle' } })
    expect((wrapper.get('input').element as HTMLInputElement).indeterminate).toBe(true)
    expect(wrapper.get('.x-checkbox').classes()).toEqual(
      expect.arrayContaining(['x-checkbox--circle', 'x-checkbox--indeterminate']),
    )
  })

  it('readonly면 클릭해도 바뀌지 않고 disabled면 input을 막는다', async () => {
    const readonly = withModel(XCheckbox, { modelValue: false, readonly: true })
    ;(readonly.get('input').element as HTMLInputElement).click()
    await readonly.vm.$nextTick()
    expect(readonly.props('modelValue')).toBe(false)
    expect(readonly.get('input').attributes('aria-readonly')).toBe('true')
    const disabled = mount(XCheckbox, { props: { disabled: true } })
    expect(disabled.get('input').attributes('disabled')).toBeDefined()
  })
})

describe('XCheckboxField', () => {
  const items = [
    { code: 'mail', label: '메일' },
    { code: 'teams', label: 'Teams' },
    { code: 'sms', label: '문자', disabled: true },
  ]

  it('role="group"으로 묶고 체크한 값을 화면 순서대로 배열에 넣는다', async () => {
    const wrapper = withModel(XCheckboxField, {
      modelValue: [],
      items,
      itemText: 'label',
      itemValue: 'code',
      vertical: true,
    })
    const group = wrapper.get('[role="group"]')
    expect(group.classes()).toContain('x-checkbox-field__group--vertical')
    const inputs = wrapper.findAll('input')
    expect(inputs).toHaveLength(3)
    expect(inputs[2]!.attributes('disabled')).toBeDefined()
    await inputs[1]!.setValue(true)
    await inputs[0]!.setValue(true)
    expect(wrapper.props('modelValue')).toEqual(['mail', 'teams'])
    await inputs[1]!.setValue(false)
    expect(wrapper.props('modelValue')).toEqual(['mail'])
  })

  it('disabled를 모든 항목에 넘긴다', () => {
    const wrapper = mount(XCheckboxField, {
      props: { items, itemText: 'label', itemValue: 'code', disabled: true },
    })
    expect(
      wrapper.findAll('input').every((input) => input.attributes('disabled') !== undefined),
    ).toBe(true)
  })
})
