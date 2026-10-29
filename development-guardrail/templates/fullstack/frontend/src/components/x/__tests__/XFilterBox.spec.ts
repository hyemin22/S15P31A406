// x-filter-box, x-filter-item: 조회·초기화 이벤트, Enter 조회, 필수 검증, 접기/펼치기, 라벨 연결
import { describe, expect, it } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import XFilterBox from '../XFilterBox.vue'
import XFilterItem from '../XFilterItem.vue'
import XTextField from '../XTextField.vue'
import { REQUIRED_MESSAGE } from '../shared'

function mountFilter(
  options: { count?: number; required?: boolean; boxProps?: Record<string, unknown> } = {},
) {
  const { count = 2, required = false, boxProps = {} } = options
  const values = Array.from({ length: count }, (_, index) => ref(index === 0 ? '처음' : ''))
  const searched = ref(0)
  const resets = ref(0)

  const Host = defineComponent({
    setup() {
      return () =>
        h(
          XFilterBox,
          { onSearch: () => searched.value++, onReset: () => resets.value++, ...boxProps },
          () =>
            values.map((value, index) =>
              h(XFilterItem, { label: `조건${index + 1}` }, () =>
                h(XTextField, {
                  modelValue: value.value,
                  'onUpdate:modelValue': (next: unknown) => (value.value = next as string),
                  rules: required && index === 0 ? 'required' : undefined,
                }),
              ),
            ),
        )
    },
  })

  const wrapper = mount(Host, { attachTo: document.body })
  return { wrapper, values, searched, resets }
}

describe('XFilterBox / XFilterItem', () => {
  it('조회 버튼과 Enter(submit)가 search를 보낸다', async () => {
    const { wrapper, searched } = mountFilter()
    const searchButton = wrapper.findAll('button').find((button) => button.text() === '조회')!
    expect(searchButton.attributes('type')).toBe('submit')
    await wrapper.get('form').trigger('submit')
    expect(searched.value).toBe(1)
    expect(wrapper.get('form').attributes('role')).toBe('search')
    wrapper.unmount()
  })

  it('초기화 버튼은 조건을 처음 값으로 되돌리고 reset을 보낸다', async () => {
    const { wrapper, values, resets } = mountFilter()
    values[0]!.value = '바뀜'
    values[1]!.value = '입력'
    await flushPromises()
    await wrapper.get('button[aria-label="초기화"]').trigger('click')
    await flushPromises()
    expect(values.map((value) => value.value)).toEqual(['처음', ''])
    expect(resets.value).toBe(1)
    expect(wrapper.get('button[aria-label="초기화"] [data-icon]').attributes('data-icon')).toBe(
      'refresh-ccw-01',
    )
    wrapper.unmount()
  })

  it('필수 조건이 비면 search를 보내지 않고 오류를 보이며, 라벨 앞에 * 를 보인다', async () => {
    const { wrapper, values, searched } = mountFilter({ required: true })
    await flushPromises()
    expect(wrapper.findAll('.x-filter-item')[0]!.find('.x-filter-item__required').exists()).toBe(
      true,
    )
    values[0]!.value = ''
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(searched.value).toBe(0)
    expect(wrapper.get('.x-helper-text--error').text()).toBe(REQUIRED_MESSAGE)
    wrapper.unmount()
  })

  it('x-filter-item 라벨의 for가 안쪽 입력 id와 이어진다', () => {
    const { wrapper } = mountFilter()
    const label = wrapper.get('.x-filter-item__label')
    expect(label.attributes('for')).toBe(wrapper.get('.x-filter-item input').attributes('id'))
    expect(label.text()).toBe('조건1')
    wrapper.unmount()
  })

  it('조건이 cols를 넘으면 첫 줄만 보이고 "상세" 버튼으로 펼친다', async () => {
    const { wrapper } = mountFilter({ count: 5 })
    await flushPromises()
    const items = () => wrapper.findAll('.x-filter-item')
    expect(items().map((item) => item.attributes('hidden') !== undefined)).toEqual([
      false,
      false,
      false,
      true,
      true,
    ])
    const toggle = wrapper.findAll('button').find((button) => button.text() === '상세')!
    expect(toggle.attributes('aria-expanded')).toBe('false')
    await toggle.trigger('click')
    await flushPromises()
    expect(items().every((item) => item.attributes('hidden') === undefined)).toBe(true)
    expect(toggle.attributes('aria-expanded')).toBe('true')
    wrapper.unmount()
  })

  it('항목이 적으면 "상세" 버튼이 없고, 버튼 문구·표시와 배경을 props로 바꾼다', () => {
    const { wrapper } = mountFilter({
      boxProps: { searchText: '검색', hideReset: true, transparent: true },
    })
    const texts = wrapper.findAll('button').map((button) => button.text())
    expect(texts).toEqual(['검색'])
    expect(wrapper.get('form').classes()).toEqual(
      expect.arrayContaining(['x-filter-box--card', 'x-filter-box--transparent']),
    )
    wrapper.unmount()
  })

  it('ref로 validate·reset을 쓸 수 있다', async () => {
    const box = ref<{ validate: () => boolean; reset: () => void }>()
    const value = ref('')
    const Host = defineComponent({
      setup: () => () =>
        h(XFilterBox, { ref: box }, () =>
          h(XFilterItem, { label: '이름' }, () =>
            h(XTextField, {
              modelValue: value.value,
              'onUpdate:modelValue': (next: unknown) => (value.value = next as string),
              rules: 'required',
            }),
          ),
        ),
    })
    const wrapper = mount(Host)
    expect(box.value!.validate()).toBe(false)
    value.value = '값'
    await flushPromises()
    expect(box.value!.validate()).toBe(true)
    box.value!.reset()
    await flushPromises()
    expect(value.value).toBe('')
    wrapper.unmount()
  })
})
