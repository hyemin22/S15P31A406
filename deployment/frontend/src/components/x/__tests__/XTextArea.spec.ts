// x-text-area: v-model, 글자·바이트 수, readonly·disabled
import { describe, expect, it } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XTextArea from '../XTextArea.vue'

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

describe('XTextArea', () => {
  it('입력하면 v-model을 바꾸고 글자 수를 보인다', async () => {
    const wrapper = withModel(XTextArea, { modelValue: '', counter: true, maxlength: 10, rows: 4 })
    const textarea = wrapper.get('textarea')
    expect(textarea.attributes('rows')).toBe('4')
    await textarea.setValue('안녕')
    expect(wrapper.props('modelValue')).toBe('안녕')
    expect(wrapper.get('.x-text-area__counter').text()).toBe('2 / 10')
  })

  it('max-byte를 넘는 입력은 UTF-8 바이트 기준으로 잘라 내고 바이트 수를 보인다', async () => {
    const wrapper = withModel(XTextArea, { modelValue: '', maxByte: 7, byteCounter: true })
    await wrapper.get('textarea').setValue('가나다')
    // 한글은 3바이트라 두 글자(6바이트)만 남습니다.
    expect(wrapper.props('modelValue')).toBe('가나')
    expect(wrapper.get('.x-text-area__counter').text()).toBe('6 / 7 byte')
  })

  it('readonly·disabled를 실제 textarea에 넘기고 외형을 바꾼다', () => {
    const readonly = mount(XTextArea, { props: { readonly: true } })
    expect(readonly.get('textarea').attributes('readonly')).toBeDefined()
    expect(readonly.get('.x-input').classes()).toContain('x-input--readonly')
    const disabled = mount(XTextArea, { props: { disabled: true } })
    expect(disabled.get('textarea').attributes('disabled')).toBeDefined()
    expect(disabled.get('.x-input').classes()).toContain('x-input--disabled')
  })
})
