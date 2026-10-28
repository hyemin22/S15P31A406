import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ListPagination from '@/components/common/ListPagination.vue'

function buttons(wrapper: ReturnType<typeof mount>) {
  const [previous, next] = wrapper.findAll('button')
  return { previous: previous!, next: next! }
}

describe('ListPagination', () => {
  it('쪽이 하나뿐이고 첫 쪽이면 그리지 않는다', () => {
    const wrapper = mount(ListPagination, { props: { page: 1, pageCount: 1 } })

    expect(wrapper.find('button').exists()).toBe(false)
  })

  it('쪽수를 보여 주고 이전·다음을 누르면 바꿀 쪽을 알린다', async () => {
    const wrapper = mount(ListPagination, { props: { page: 2, pageCount: 3 } })
    const { previous, next } = buttons(wrapper)

    expect(wrapper.text()).toContain('2 / 3')
    await previous.trigger('click')
    await next.trigger('click')

    expect(wrapper.emitted('change')).toEqual([[1], [3]])
  })

  it('첫 쪽에서는 이전을, 마지막 쪽에서는 다음을 잠근다', () => {
    expect(
      buttons(mount(ListPagination, { props: { page: 1, pageCount: 2 } })).previous.attributes(),
    ).toHaveProperty('disabled')
    expect(
      buttons(mount(ListPagination, { props: { page: 2, pageCount: 2 } })).next.attributes(),
    ).toHaveProperty('disabled')
  })

  it('목록이 줄어 쪽이 하나만 남아도 지금 쪽이 뒤면 돌아갈 수 있게 그린다', () => {
    const wrapper = mount(ListPagination, { props: { page: 3, pageCount: 1 } })

    expect(buttons(wrapper).previous.attributes()).not.toHaveProperty('disabled')
  })

  it('불러오는 동안에는 두 버튼을 모두 잠근다', () => {
    const { previous, next } = buttons(
      mount(ListPagination, { props: { page: 2, pageCount: 3, disabled: true } }),
    )

    expect(previous.attributes()).toHaveProperty('disabled')
    expect(next.attributes()).toHaveProperty('disabled')
  })
})
