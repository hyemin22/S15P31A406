// x-search-field: Enter·버튼 검색, readonly + enable-search, icon
import { describe, expect, it } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XSearchField from '../XSearchField.vue'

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

describe('XSearchField', () => {
  it('Enter와 검색 버튼이 현재 값으로 search를 보낸다', async () => {
    const wrapper = withModel(XSearchField, { modelValue: '' })
    const input = wrapper.get('input')
    await input.setValue('gscode')
    await input.trigger('keydown', { key: 'Enter' })
    await wrapper.get('button[aria-label="검색"]').trigger('click')
    expect(wrapper.emitted('search')).toEqual([['gscode'], ['gscode']])
    expect(wrapper.get('[data-icon]').attributes('data-icon')).toBe('search-md')
  })

  it('readonly + enable-search면 입력은 막고 검색 버튼은 눌린다', async () => {
    const wrapper = mount(XSearchField, {
      props: { modelValue: '고정', readonly: true, enableSearch: true },
    })
    expect(wrapper.get('input').attributes('readonly')).toBeDefined()
    const button = wrapper.get('button[aria-label="검색"]')
    expect(button.attributes('disabled')).toBeUndefined()
    await button.trigger('click')
    expect(wrapper.emitted('search')).toEqual([['고정']])
  })

  it('readonly만 주면 검색도 막고, icon으로 아이콘을 바꾼다', async () => {
    const wrapper = mount(XSearchField, { props: { readonly: true, icon: 'search-sm' } })
    const button = wrapper.get('button[aria-label="검색"]')
    expect(button.attributes('disabled')).toBeDefined()
    await wrapper.get('input').trigger('keydown', { key: 'Enter' })
    expect(wrapper.emitted('search')).toBeUndefined()
    expect(wrapper.get('[data-icon]').attributes('data-icon')).toBe('search-sm')
  })
})
