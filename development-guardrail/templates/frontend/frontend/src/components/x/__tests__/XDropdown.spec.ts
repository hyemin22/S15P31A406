// x-dropdown: 열기·선택, "선택 없음", placeholder, readonly·disabled, required 검증
import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import XDropdown from '../XDropdown.vue'

const items = [
  { value: 'dev', text: '개발' },
  { value: 'prod', text: '운영' },
  { value: 'old', text: '중단', disabled: true },
]

function withModel(props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(XDropdown, {
    attachTo: document.body,
    props: {
      items,
      ...props,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
    },
  })
  return wrapper
}

async function openMenu(wrapper: VueWrapper) {
  await wrapper.get('button').trigger('keydown', { key: 'Enter' })
  await flushPromises()
}

function option(text: string): HTMLElement {
  const found = [...document.body.querySelectorAll<HTMLElement>('[role="option"]')].find(
    (element) => element.textContent?.trim() === text,
  )
  if (!found) throw new Error(`항목을 찾지 못했습니다: ${text}`)
  return found
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('XDropdown', () => {
  it('값이 없으면 placeholder를, 있으면 항목 글자를 보인다', async () => {
    const wrapper = withModel({ modelValue: undefined, placeholder: '환경 선택' })
    expect(wrapper.get('.x-dropdown__placeholder').text()).toBe('환경 선택')
    await wrapper.setProps({ modelValue: 'prod' })
    expect(wrapper.get('.x-dropdown__text').text()).toBe('운영')
    wrapper.unmount()
  })

  it('키보드로 열고 항목을 고르면 v-model과 change를 바꾼다', async () => {
    const wrapper = withModel({ modelValue: undefined })
    await openMenu(wrapper)
    expect(document.body.querySelector('.x-menu')).not.toBeNull()
    expect(option('중단').hasAttribute('data-disabled')).toBe(true)
    option('운영').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
    await flushPromises()
    expect(wrapper.props('modelValue')).toBe('prod')
    expect(wrapper.emitted('change')).toEqual([['prod']])
    wrapper.unmount()
  })

  it('no-select 항목을 고르면 모델을 undefined로 비운다', async () => {
    const wrapper = withModel({ modelValue: 'dev', noSelect: true, msgNoSelect: '전체' })
    await openMenu(wrapper)
    option('전체').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
    await flushPromises()
    expect(wrapper.props('modelValue')).toBeUndefined()
    wrapper.unmount()
  })

  it('item-text·item-value로 다른 키 이름을 쓴다', () => {
    const wrapper = mount(XDropdown, {
      props: {
        items: [{ id: 7, name: '배포 플랫폼' }],
        itemText: 'name',
        itemValue: 'id',
        modelValue: 7,
      },
    })
    expect(wrapper.get('.x-dropdown__text').text()).toBe('배포 플랫폼')
  })

  it('readonly면 열리지 않고 disabled면 트리거를 막는다', async () => {
    const readonly = withModel({ modelValue: 'dev', readonly: true })
    await openMenu(readonly)
    expect(document.body.querySelector('.x-menu')).toBeNull()
    expect(readonly.get('button').classes()).toContain('x-input--readonly')
    readonly.unmount()

    const disabled = mount(XDropdown, { props: { items, disabled: true } })
    expect(disabled.get('button').attributes('disabled')).toBeDefined()
    expect(disabled.get('button').classes()).toContain('x-input--disabled')
  })
})
