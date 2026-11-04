// x-spinner: 회전 아이콘, 화면 읽기 프로그램용 문구, 전역 로딩도 같은 스피너를 씀
import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import XSpinner from '../XSpinner.vue'
import XGlobalLayer from '../XGlobalLayer.vue'
import { loading, resetGlobalLayer } from '../global'

describe('XSpinner', () => {
  afterEach(resetGlobalLayer)

  it('회전하는 loading 아이콘과 기본 문구를 status로 알린다', () => {
    const wrapper = mount(XSpinner)
    const status = wrapper.get('[role="status"]')
    expect(status.text()).toBe('불러오는 중')
    expect(wrapper.get('.x-icon').classes()).toContain('x-icon--spin')
    expect(wrapper.get('.x-icon').attributes('data-icon')).toBe('loading-02')
    expect(wrapper.get('.x-icon').attributes('style')).toContain('--x-size-icon-lg')
  })

  it('크기와 문구를 바꿀 수 있다', () => {
    const wrapper = mount(XSpinner, { props: { size: 'md', label: '앱 상세를 불러오는 중' } })
    expect(wrapper.get('[role="status"]').text()).toBe('앱 상세를 불러오는 중')
    expect(wrapper.get('.x-icon').attributes('style')).toContain('--x-size-icon-md')
  })

  it('전역 로딩($loading)도 같은 스피너로 「처리 중」을 알린다', async () => {
    const wrapper = mount(XGlobalLayer)
    expect(wrapper.find('.x-loading').exists()).toBe(false)
    let finish = () => {}
    const run = loading(() => new Promise<void>((resolve) => (finish = resolve)))()
    await flushPromises()
    expect(wrapper.get('.x-loading .x-spinner').text()).toBe('처리 중')
    finish()
    await run
    await flushPromises()
    expect(wrapper.find('.x-loading').exists()).toBe(false)
  })
})
