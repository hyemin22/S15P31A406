// x-tab-box / x-tab: 라벨 등록, 전환, onTabChange 취소, 화살표 키
import { describe, expect, it } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import XTab from '../XTab.vue'
import XTabBox from '../XTabBox.vue'

function mountTabs(onTabChange?: (next: string | number, prev?: string | number) => unknown) {
  const current = ref<string | number>('a')
  const Host = defineComponent({
    setup() {
      return () =>
        h(
          XTabBox,
          {
            currentTab: current.value,
            'onUpdate:currentTab': (value: string | number | undefined) => {
              if (value !== undefined) current.value = value
            },
            onTabChange: onTabChange as never,
          },
          () => [
            h(XTab, { value: 'a', label: '개요' }, () => '개요 내용'),
            h(XTab, { value: 'b' }, { label: () => h('em', '로그'), default: () => '로그 내용' }),
            h(XTab, { value: 'c', label: '설정', disabled: true }, () => '설정 내용'),
            h(XTab, { value: 'd', label: '권한' }, () => '권한 내용'),
          ],
        )
    },
  })
  const wrapper = mount(Host, { attachTo: document.body })
  return { wrapper, current }
}

describe('XTabBox', () => {
  it('x-tab이 등록한 라벨로 tablist를 그리고 선택 탭의 패널만 보인다', async () => {
    const { wrapper } = mountTabs()
    await flushPromises()
    const tabs = wrapper.findAll('[role="tab"]')
    expect(tabs.map((tab) => tab.text())).toEqual(['개요', '로그', '설정', '권한'])
    expect(tabs[1]!.find('em').exists()).toBe(true)
    expect(tabs[0]!.attributes('aria-selected')).toBe('true')
    const panel = wrapper.get('[role="tabpanel"]')
    expect(panel.text()).toBe('개요 내용')
    expect(panel.attributes('aria-labelledby')).toBe(tabs[0]!.attributes('id'))
    expect(tabs[0]!.attributes('aria-controls')).toBe(panel.attributes('id'))
    wrapper.unmount()
  })

  it('탭을 누르면 current-tab을 바꾸고 막힌 탭은 무시한다', async () => {
    const { wrapper, current } = mountTabs()
    await flushPromises()
    await wrapper.findAll('[role="tab"]')[1]!.trigger('click')
    await flushPromises()
    expect(current.value).toBe('b')
    expect(wrapper.get('[role="tabpanel"]').text()).toBe('로그 내용')

    await wrapper.findAll('[role="tab"]')[2]!.trigger('click')
    await flushPromises()
    expect(current.value).toBe('b')
    wrapper.unmount()
  })

  it('onTabChange가 false를 돌려주면(Promise 포함) 전환을 취소한다', async () => {
    const calls: unknown[] = []
    const { wrapper, current } = mountTabs(async (next, prev) => {
      calls.push([next, prev])
      return next !== 'b'
    })
    await flushPromises()
    await wrapper.findAll('[role="tab"]')[1]!.trigger('click')
    await flushPromises()
    expect(calls).toEqual([['b', 'a']])
    expect(current.value).toBe('a')

    await wrapper.findAll('[role="tab"]')[3]!.trigger('click')
    await flushPromises()
    expect(current.value).toBe('d')
    wrapper.unmount()
  })

  it('좌우 화살표 키로 막힌 탭을 건너뛰며 이동한다', async () => {
    const { wrapper, current } = mountTabs()
    await flushPromises()
    await wrapper.findAll('[role="tab"]')[0]!.trigger('keydown', { key: 'ArrowRight' })
    await flushPromises()
    expect(current.value).toBe('b')
    await wrapper.findAll('[role="tab"]')[1]!.trigger('keydown', { key: 'ArrowRight' })
    await flushPromises()
    expect(current.value).toBe('d')
    expect(document.activeElement?.textContent).toBe('권한')
    await wrapper.findAll('[role="tab"]')[3]!.trigger('keydown', { key: 'ArrowLeft' })
    await flushPromises()
    expect(current.value).toBe('b')
    wrapper.unmount()
  })
})
