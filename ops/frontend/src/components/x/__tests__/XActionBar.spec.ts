// x-action-bar, x-footer, x-divider, x-button-group, x-toggle-button처럼 짧은 컴포넌트를 함께 확인합니다.
import { describe, expect, it } from 'vitest'
import { h } from 'vue'
import { mount } from '@vue/test-utils'
import XActionBar from '../XActionBar.vue'
import XButtonGroup from '../XButtonGroup.vue'
import XDivider from '../XDivider.vue'
import XFooter from '../XFooter.vue'
import XSkeleton from '../XSkeleton.vue'
import XToggleButton from '../XToggleButton.vue'

describe('XActionBar', () => {
  it('총 건수를 천 단위로 보이고 숫자를 강조한다', () => {
    const wrapper = mount(XActionBar, { props: { total: 1234 } })
    expect(wrapper.get('.x-action-bar__count').text().replace(/\s+/g, ' ')).toBe('총 1,234')
    expect(wrapper.get('.x-action-bar__number').text()).toBe('1,234')
  })

  it('선택 건수·설명·오른쪽 버튼 슬롯을 그린다', () => {
    const wrapper = mount(XActionBar, {
      props: { total: 0, selectedCount: 2, description: '최근 30일' },
      slots: { default: () => h('button', { class: 'download' }, '다운로드') },
    })
    const counts = wrapper
      .findAll('.x-action-bar__count')
      .map((node) => node.text().replace(/\s+/g, ' '))
    expect(counts).toEqual(['총 0', '선택 2'])
    expect(wrapper.get('.x-action-bar__description').text()).toBe('최근 30일')
    expect(wrapper.find('.x-action-bar__right .download').exists()).toBe(true)
  })

  it('total이 없으면 건수를 그리지 않는다', () => {
    const wrapper = mount(XActionBar)
    expect(wrapper.find('.x-action-bar__count').exists()).toBe(false)
  })
})

describe('XFooter', () => {
  it('left와 default 슬롯을 양쪽에 둔다', () => {
    const wrapper = mount(XFooter, {
      slots: { left: () => '왼쪽', default: () => '오른쪽', top: () => '위' },
    })
    expect(wrapper.classes()).toContain('x-footer--medium')
    expect(wrapper.get('.x-footer__left').text()).toBe('왼쪽')
    expect(wrapper.get('.x-footer__right').text()).toBe('오른쪽')
    expect(wrapper.get('.x-footer__top').text()).toBe('위')
  })
})

describe('XDivider', () => {
  it('separator로 그리고 방향과 가운데 글자를 알린다', () => {
    const plain = mount(XDivider, { props: { size: 'xlarge', padding: 'large' } })
    expect(plain.attributes('role')).toBe('separator')
    expect(plain.attributes('style')).toContain('--x-divider-width: var(--x-border-width-xl)')
    expect(plain.attributes('style')).toContain('--x-divider-padding: var(--x-spacing-lg)')

    const vertical = mount(XDivider, { props: { direction: 'vertical' } })
    expect(vertical.attributes('aria-orientation')).toBe('vertical')

    const text = mount(XDivider, { props: { text: '또는' } })
    expect(text.attributes('aria-label')).toBe('또는')
    expect(text.text()).toBe('또는')
  })
})

describe('XButtonGroup', () => {
  it('항목을 붙은 버튼으로 그리고 누른 항목을 보낸다', async () => {
    const items = [
      { text: '목록', value: 'list' },
      { text: '카드', value: 'card', disabled: true },
    ]
    const wrapper = mount(XButtonGroup, { props: { items, label: '보기 방식' } })
    expect(wrapper.attributes('role')).toBe('group')
    const buttons = wrapper.findAll('button')
    await buttons[0]!.trigger('click')
    await buttons[1]!.trigger('click')
    expect(wrapper.emitted('click')).toEqual([[items[0]]])
  })
})

describe('XToggleButton', () => {
  it('누르면 값을 바꾸고 aria-pressed와 채운 아이콘으로 알린다', async () => {
    const wrapper = mount(XToggleButton, {
      props: {
        label: '즐겨찾기',
        modelValue: false,
        'onUpdate:modelValue': (value: boolean) => wrapper.setProps({ modelValue: value }),
      },
    })
    expect(wrapper.attributes('aria-pressed')).toBe('false')
    expect(wrapper.attributes('aria-label')).toBe('즐겨찾기')
    expect(wrapper.find('[data-icon="star-01"]').exists()).toBe(true)
    await wrapper.trigger('click')
    expect(wrapper.props('modelValue')).toBe(true)
    expect(wrapper.attributes('aria-pressed')).toBe('true')
    expect(wrapper.find('[data-icon="star-01_solid"]').exists()).toBe(true)
    expect(wrapper.attributes('style')).toContain('var(--x-color-fg-challenge)')
  })
})

describe('XSkeleton', () => {
  it('크기를 받고 화면 읽기 프로그램에는 숨긴다', () => {
    const wrapper = mount(XSkeleton, { props: { width: '40px', shape: 'circle' } })
    expect(wrapper.attributes('aria-hidden')).toBe('true')
    expect(wrapper.attributes('style')).toContain('width: 40px')
    expect(wrapper.classes()).toContain('x-skeleton--circle')
  })
})
