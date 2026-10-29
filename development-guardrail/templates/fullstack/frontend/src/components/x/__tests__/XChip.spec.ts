// x-chip: 삭제, 클릭, 선택 상태
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import XChip from '../XChip.vue'

describe('XChip', () => {
  it('삭제 버튼을 누르면 delete를 보내고 click은 보내지 않는다', async () => {
    const wrapper = mount(XChip, { props: { text: '운영', clickable: true, removeButton: true } })
    const remove = wrapper.get('.x-chip__remove')
    expect(remove.attributes('aria-label')).toBe('삭제')
    await remove.trigger('click')
    expect(wrapper.emitted('delete')).toHaveLength(1)
    expect(wrapper.emitted('click')).toBeUndefined()
  })

  it('clickable이면 버튼으로 그리고 click을 보낸다', async () => {
    const wrapper = mount(XChip, { props: { text: '개발', clickable: true, selected: true } })
    const main = wrapper.get('button.x-chip__main')
    expect(main.attributes('aria-pressed')).toBe('true')
    expect(wrapper.classes()).toContain('x-chip--selected')
    await main.trigger('click')
    expect(wrapper.emitted('click')).toHaveLength(1)
  })

  it('clickable이 아니면 버튼이 아니고 aria-pressed도 없다', async () => {
    const wrapper = mount(XChip, { props: { text: '태그', leadingIcon: 'tag-01' } })
    expect(wrapper.find('button').exists()).toBe(false)
    expect(wrapper.find('[aria-pressed]').exists()).toBe(false)
    expect(wrapper.find('[data-icon="tag-01"]').exists()).toBe(true)
    await wrapper.get('.x-chip__main').trigger('click')
    expect(wrapper.emitted('click')).toBeUndefined()
  })
})
