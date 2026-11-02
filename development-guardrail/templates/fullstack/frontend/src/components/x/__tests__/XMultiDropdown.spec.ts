// x-multi-dropdown: 다중 선택, 전체 선택, 적용 버튼, 트리거 글자, readonly
import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import XDropdown from '../XDropdown.vue'
import XMultiDropdown from '../XMultiDropdown.vue'

const items = [
  { value: 'a', text: '가' },
  { value: 'b', text: '나' },
  { value: 'c', text: '다' },
  { value: 'd', text: '라' },
]

function withModel(props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(XMultiDropdown, {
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
  await wrapper.get('button').trigger('click')
  await flushPromises()
}

function checkbox(text: string): HTMLInputElement {
  const label = [
    ...document.body.querySelectorAll<HTMLElement>('.x-multi-dropdown__menu .x-checkbox'),
  ].find((element) => element.textContent?.trim() === text)
  const input = label?.querySelector<HTMLInputElement>('input')
  if (!input) throw new Error(`항목을 찾지 못했습니다: ${text}`)
  return input
}

async function click(input: HTMLInputElement) {
  input.click()
  await flushPromises()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('XMultiDropdown', () => {
  it('항목을 체크하면 화면 순서대로 배열 모델을 바꾸고 트리거에 쉼표로 잇는다', async () => {
    const wrapper = withModel({ modelValue: [] })
    expect(wrapper.get('.x-multi-dropdown__placeholder').text()).toBe('선택')
    await openMenu(wrapper)
    await click(checkbox('다'))
    await click(checkbox('가'))
    expect(wrapper.props('modelValue')).toEqual(['a', 'c'])
    expect(wrapper.get('.x-multi-dropdown__value').text()).toBe('가, 다')
    wrapper.unmount()
  })

  it('max-display보다 많이 고르면 "N개 선택"으로 줄인다', () => {
    const wrapper = mount(XMultiDropdown, {
      props: { items, modelValue: ['a', 'b', 'c'], maxDisplay: 2 },
    })
    expect(wrapper.get('.x-multi-dropdown__value').text()).toBe('3개 선택')
  })

  it('select-all로 전체를 고르고 풀며, 일부만 고르면 indeterminate다', async () => {
    const wrapper = withModel({ modelValue: ['b'], selectAll: true })
    await openMenu(wrapper)
    expect(checkbox('전체 선택').indeterminate).toBe(true)
    await click(checkbox('전체 선택'))
    expect(wrapper.props('modelValue')).toEqual(['a', 'b', 'c', 'd'])
    await click(checkbox('전체 선택'))
    expect(wrapper.props('modelValue')).toEqual([])
    wrapper.unmount()
  })

  it('apply-btn이면 적용을 눌러야 모델에 반영한다', async () => {
    const wrapper = withModel({ modelValue: [], applyBtn: true })
    await openMenu(wrapper)
    await click(checkbox('나'))
    expect(wrapper.props('modelValue')).toEqual([])
    const apply = [...document.body.querySelectorAll<HTMLButtonElement>('button')].find(
      (button) => button.textContent?.trim() === '적용',
    )
    apply!.click()
    await flushPromises()
    expect(wrapper.props('modelValue')).toEqual(['b'])
    expect(wrapper.emitted('change')).toEqual([[['b']]])
    wrapper.unmount()
  })

  it('readonly면 열리지 않는다', async () => {
    const wrapper = withModel({ modelValue: ['a'], readonly: true })
    await openMenu(wrapper)
    expect(document.body.querySelector('.x-multi-dropdown__menu')).toBeNull()
    expect(wrapper.get('button').classes()).toContain('x-input--readonly')
    wrapper.unmount()
  })

  it('x-dropdown 목록과 함께 열리지 않고, 나중에 연 목록만 남는다', async () => {
    const pair = mount(
      {
        components: { XDropdown, XMultiDropdown },
        data: () => ({ items, many: [], one: undefined }),
        template: `<div>
          <XMultiDropdown id="many" v-model="many" :items="items" />
          <XDropdown id="one" v-model="one" :items="items" />
        </div>`,
      },
      { attachTo: document.body },
    )
    const menus = () => ({
      many: document.body.querySelector('.x-multi-dropdown__menu') !== null,
      one: document.body.querySelector('.x-dropdown__menu') !== null,
    })

    await pair.get('#one').trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(menus()).toEqual({ many: false, one: true })

    await pair.get('#many').trigger('click')
    await flushPromises()
    expect(menus()).toEqual({ many: true, one: false })

    await pair.get('#one').trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(menus()).toEqual({ many: false, one: true })
    pair.unmount()
  })
})
