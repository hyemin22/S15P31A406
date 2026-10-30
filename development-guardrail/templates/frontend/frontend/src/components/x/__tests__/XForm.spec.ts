// x-form, x-form-item, x-input-label: 라벨-입력 연결, required 표시, validate·resetForm, readonly 전파, submit
import { describe, expect, it } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import XCheckbox from '../XCheckbox.vue'
import XCheckboxField from '../XCheckboxField.vue'
import XDropdown from '../XDropdown.vue'
import XForm from '../XForm.vue'
import XFormItem from '../XFormItem.vue'
import XInputLabel from '../XInputLabel.vue'
import XRadioField from '../XRadioField.vue'
import XTextArea from '../XTextArea.vue'
import XTextField from '../XTextField.vue'
import { REQUIRED_MESSAGE } from '../shared'

type FormApi = { validate: () => boolean; resetForm: () => void; resetValidation: () => void }

function mountForm(formProps: Record<string, unknown> = {}) {
  const name = ref('초기 이름')
  const env = ref<unknown>(undefined)
  const agree = ref<boolean>(false)
  const notes = ref('')
  const channels = ref<unknown[]>([])
  const kind = ref<unknown>(undefined)
  const form = ref<FormApi>()
  const submitted = ref(0)

  const Host = defineComponent({
    setup() {
      return () =>
        h(
          XForm,
          {
            ref: form,
            cols: 2,
            labelWidth: 'medium',
            onSubmit: () => submitted.value++,
            ...formProps,
          },
          () => [
            h(XFormItem, { label: '이름', info: '서비스 이름' }, () =>
              h(XTextField, {
                modelValue: name.value,
                'onUpdate:modelValue': (value: unknown) => (name.value = value as string),
                rules: 'required',
                essential: true,
              }),
            ),
            h(XFormItem, { label: '환경' }, () =>
              h(XDropdown, {
                modelValue: env.value,
                'onUpdate:modelValue': (value: unknown) => (env.value = value),
                items: [{ value: 'dev', text: '개발' }],
                rules: 'required',
              }),
            ),
            h(XFormItem, { label: '동의' }, () =>
              h(XCheckbox, {
                modelValue: agree.value,
                'onUpdate:modelValue': (value: unknown) => (agree.value = value === true),
                text: '동의합니다',
                rules: 'required',
              }),
            ),
            h(XFormItem, { label: '알림', required: true }, () =>
              h(XCheckboxField, {
                modelValue: channels.value,
                'onUpdate:modelValue': (value: unknown) => (channels.value = value as unknown[]),
                items: [{ value: 'mail', text: '메일' }],
              }),
            ),
            h(XFormItem, { label: '종류' }, () =>
              h(XRadioField, {
                modelValue: kind.value,
                'onUpdate:modelValue': (value: unknown) => (kind.value = value),
                items: [{ value: 'a', text: 'A' }],
                rules: 'required',
              }),
            ),
            h(XFormItem, { label: '메모', span: 2, lines: 2 }, () =>
              h(XTextArea, {
                modelValue: notes.value,
                'onUpdate:modelValue': (value: unknown) => (notes.value = value as string),
              }),
            ),
            h(XFormItem, { empty: true }),
          ],
        )
    },
  })

  const wrapper = mount(Host, { attachTo: document.body })
  return { wrapper, form, name, env, agree, notes, channels, kind, submitted }
}

describe('XForm / XFormItem', () => {
  it('x-form-item 라벨의 for가 안쪽 입력 id와 이어지고, 그룹은 aria-labelledby로 이어진다', () => {
    const { wrapper } = mountForm()
    const labels = wrapper.findAll('.x-form-item__label-text')
    const nameInput = wrapper.get('.x-text-field input')
    expect(labels[0]!.attributes('for')).toBe(nameInput.attributes('id'))
    const dropdownTrigger = wrapper.get('.x-dropdown button')
    expect(labels[1]!.attributes('for')).toBe(dropdownTrigger.attributes('id'))
    const group = wrapper.get('[role="group"]')
    expect(group.attributes('aria-labelledby')).toBe(labels[3]!.attributes('id'))
    const radiogroup = wrapper.get('[role="radiogroup"]')
    expect(radiogroup.attributes('aria-labelledby')).toBe(labels[4]!.attributes('id'))
    wrapper.unmount()
  })

  it('rules="required"인 입력과 required prop은 라벨 앞에 * 를 보인다', async () => {
    const { wrapper } = mountForm()
    await flushPromises()
    const items = wrapper.findAll('.x-form-item')
    const hasMark = items.map((item) => item.find('.x-form-item__required').exists())
    // 이름·환경·동의·알림(required prop)·종류는 표시, 메모·빈 칸은 없음
    expect(hasMark).toEqual([true, true, true, true, true, false, false])
    expect(items[0]!.find('.x-tooltip-button').exists()).toBe(true)
    expect(items[5]!.attributes('style')).toContain('span 2')
    wrapper.unmount()
  })

  it('validate()는 모든 입력을 검사해 오류 문구를 보이고, 다 채우면 true다', async () => {
    const { wrapper, form, name, env, agree, kind } = mountForm()
    name.value = ''
    await flushPromises()
    expect(form.value!.validate()).toBe(false)
    await flushPromises()
    const errors = wrapper.findAll('.x-helper-text--error').map((node) => node.text())
    expect(errors).toEqual([REQUIRED_MESSAGE, REQUIRED_MESSAGE, REQUIRED_MESSAGE, REQUIRED_MESSAGE])
    expect(wrapper.get('.x-text-field input').attributes('aria-invalid')).toBe('true')
    expect(wrapper.get('.x-dropdown button').attributes('aria-invalid')).toBe('true')

    name.value = '배포 포털'
    env.value = 'dev'
    agree.value = true
    kind.value = 'a'
    await flushPromises()
    // 이미 보인 오류는 값이 바뀌면 다시 검사합니다.
    expect(wrapper.findAll('.x-helper-text--error')).toHaveLength(0)
    expect(form.value!.validate()).toBe(true)
    wrapper.unmount()
  })

  it('resetForm()은 처음 값으로 되돌리고 오류를 지운다', async () => {
    const { wrapper, form, name, env, agree } = mountForm()
    name.value = '바뀐 이름'
    env.value = 'dev'
    agree.value = true
    await flushPromises()
    form.value!.resetForm()
    await flushPromises()
    expect(name.value).toBe('초기 이름')
    expect(env.value).toBeUndefined()
    expect(agree.value).toBe(false)

    form.value!.validate()
    await flushPromises()
    expect(wrapper.findAll('.x-helper-text--error').length).toBeGreaterThan(0)
    form.value!.resetValidation()
    await flushPromises()
    expect(wrapper.findAll('.x-helper-text--error')).toHaveLength(0)
    wrapper.unmount()
  })

  it('readonly·disabled를 안쪽 입력에 전파한다', () => {
    const readonly = mountForm({ readonly: true })
    expect(readonly.wrapper.get('.x-text-field input').attributes('readonly')).toBeDefined()
    expect(readonly.wrapper.get('textarea').attributes('readonly')).toBeDefined()
    readonly.wrapper.unmount()
    const disabled = mountForm({ disabled: true })
    expect(disabled.wrapper.get('.x-text-field input').attributes('disabled')).toBeDefined()
    expect(disabled.wrapper.get('.x-dropdown button').attributes('disabled')).toBeDefined()
    expect(disabled.wrapper.get('.x-checkbox input').attributes('disabled')).toBeDefined()
    disabled.wrapper.unmount()
  })

  it('cols·label-width를 격자 변수로 두고 submit을 알린다', async () => {
    const { wrapper, submitted } = mountForm()
    const formElement = wrapper.get('form')
    expect(formElement.attributes('style')).toContain('--x-form-cols: 2')
    expect(formElement.attributes('style')).toContain('--x-form-label-width: 160px')
    await formElement.trigger('submit')
    expect(submitted.value).toBe(1)
    wrapper.unmount()
  })
})

describe('XInputLabel', () => {
  it('for로 입력을 잇고 required면 * 를 보인다', () => {
    const wrapper = mount(XInputLabel, {
      props: { for: 'target', required: true },
      slots: { default: '기간' },
    })
    expect(wrapper.attributes('for')).toBe('target')
    expect(wrapper.get('.x-input-label__required').text()).toBe('*')
    expect(wrapper.text()).toContain('기간')
  })
})
