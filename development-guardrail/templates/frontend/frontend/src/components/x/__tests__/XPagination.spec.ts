// x-pagination: 10개 묶음 번호, 이동 이벤트, 쪽당 개수
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import XPagination from '../XPagination.vue'

function pagination(pageIndex: number, totalPages = 23) {
  return { totalCount: totalPages * 10, totalPages, pageIndex, pageSize: 10 }
}

describe('XPagination', () => {
  it('현재 페이지가 속한 10개 묶음을 보이고 현재 페이지를 표시한다', () => {
    const wrapper = mount(XPagination, { props: { pagination: pagination(13) } })
    expect(wrapper.get('nav').attributes('aria-label')).toBe('페이지 이동')
    const numbers = wrapper.findAll('.x-pagination__pages button').map((button) => button.text())
    expect(numbers).toEqual(['11', '12', '13', '14', '15', '16', '17', '18', '19', '20'])
    const current = wrapper.get('[aria-current="page"]')
    expect(current.text()).toBe('13')
    expect(current.classes()).toContain('x-pagination__button--current')
  })

  it('번호·이전·다음·처음·마지막 버튼이 move를 보낸다', async () => {
    const wrapper = mount(XPagination, { props: { pagination: pagination(13) } })
    await wrapper.findAll('.x-pagination__pages button')[4]!.trigger('click')
    await wrapper.get('[aria-label="이전 페이지"]').trigger('click')
    await wrapper.get('[aria-label="다음 페이지"]').trigger('click')
    await wrapper.get('[aria-label="처음 페이지"]').trigger('click')
    await wrapper.get('[aria-label="마지막 페이지"]').trigger('click')
    expect(wrapper.emitted('move')).toEqual([[15], [12], [14], [1], [23]])
  })

  it('첫 페이지에서는 처음·이전이 막히고 현재 페이지는 다시 보내지 않는다', async () => {
    const wrapper = mount(XPagination, { props: { pagination: pagination(1, 3) } })
    expect(wrapper.get('[aria-label="처음 페이지"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[aria-label="이전 페이지"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[aria-current="page"]').trigger('click')
    expect(wrapper.emitted('move')).toBeUndefined()
  })

  it('page-sizes가 있을 때만 쪽당 개수 선택을 보이고 바꾸면 알린다', async () => {
    const plain = mount(XPagination, { props: { pagination: pagination(1) } })
    expect(plain.find('select').exists()).toBe(false)

    const wrapper = mount(XPagination, {
      props: { pagination: pagination(1), pageSizes: [10, 20, 50] },
    })
    await wrapper.get('select').setValue('20')
    expect(wrapper.emitted('update:pageSize')).toEqual([[20]])
  })
})
