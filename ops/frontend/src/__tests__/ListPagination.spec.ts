import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ListPagination from '@/components/common/ListPagination.vue'

function pageButton(wrapper: ReturnType<typeof mount>, label: string) {
  return wrapper.get(`button[aria-label="${label}"]`)
}

describe('ListPagination', () => {
  it('쪽이 하나뿐이어도 1쪽 번호를 그린다', () => {
    const wrapper = mount(ListPagination, { props: { page: 1, pageCount: 1 } })

    expect(pageButton(wrapper, '1페이지').attributes('aria-current')).toBe('page')
  })

  it('번호와 이전 · 다음을 누르면 바꿀 쪽을 알린다', async () => {
    const wrapper = mount(ListPagination, { props: { page: 2, pageCount: 3 } })

    expect(pageButton(wrapper, '2페이지').attributes('aria-current')).toBe('page')
    await pageButton(wrapper, '3페이지').trigger('click')
    await pageButton(wrapper, '이전 페이지').trigger('click')

    expect(wrapper.emitted('change')).toEqual([[3], [1]])
  })

  it('목록이 줄어 지금 쪽이 마지막 쪽보다 뒤여도 앞쪽으로 돌아갈 수 있다', async () => {
    const wrapper = mount(ListPagination, { props: { page: 3, pageCount: 1 } })

    expect(pageButton(wrapper, '3페이지').attributes('aria-current')).toBe('page')
    await pageButton(wrapper, '1페이지').trigger('click')

    expect(wrapper.emitted('change')).toEqual([[1]])
  })

  it('불러오는 동안에는 잠그고 눌러도 쪽을 바꾸지 않는다', async () => {
    const wrapper = mount(ListPagination, { props: { page: 2, pageCount: 3, disabled: true } })

    expect(wrapper.get('.x-pagination').attributes()).toHaveProperty('inert')
    await pageButton(wrapper, '3페이지').trigger('click')

    expect(wrapper.emitted('change')).toBeUndefined()
  })
})
