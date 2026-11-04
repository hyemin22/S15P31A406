// x-drop-holder: 트리거 슬롯, 메뉴 선택, 선택 표시
import { afterEach, describe, expect, it } from 'vitest'
import { h } from 'vue'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import XDropHolder from '../XDropHolder.vue'

const items = [
  { value: 'edit', text: '수정', icon: 'edit-01' },
  { value: 'off', text: '중지', disabled: true },
  { value: 'delete', text: '삭제', color: 'error' as const },
]

let wrapper: VueWrapper | null = null

afterEach(() => {
  wrapper?.unmount()
  wrapper = null
  document.body.innerHTML = ''
})

function mountHolder(props: Record<string, unknown> = {}) {
  const mounted = mount(XDropHolder, {
    attachTo: document.body,
    props: { items, ...props },
    slots: {
      default: ({ opened }: { opened: boolean }) =>
        h('button', { type: 'button', class: 'trigger' }, opened ? '닫기' : '더보기'),
    },
  })
  wrapper = mounted
  return mounted
}

async function open(target: VueWrapper) {
  await target.get('.trigger').trigger('click', { button: 0 })
  await flushPromises()
}

describe('XDropHolder', () => {
  it('트리거를 누르면 메뉴를 열고 default 슬롯에 opened를 넘긴다', async () => {
    const holder = mountHolder()
    expect(holder.get('.trigger').text()).toBe('더보기')
    expect(holder.get('.trigger').attributes('aria-haspopup')).toBe('menu')
    await open(holder)
    expect(holder.get('.trigger').text()).toBe('닫기')
    const menuItems = document.querySelectorAll('[role="menuitem"]')
    expect([...menuItems].map((item) => item.textContent?.trim())).toEqual(['수정', '중지', '삭제'])
    expect(menuItems[2]!.classList.contains('x-drop-holder__item--error')).toBe(true)
  })

  it('항목을 고르면 click-menu를 보내고 메뉴를 닫는다', async () => {
    const holder = mountHolder()
    await open(holder)
    ;(document.querySelectorAll('[role="menuitem"]')[2] as HTMLElement).click()
    await flushPromises()
    expect(holder.emitted('click-menu')).toEqual([[items[2]]])
    const openEvents = holder.emitted('update:open') ?? []
    expect(openEvents[openEvents.length - 1]).toEqual([false])
  })

  it('show-selected면 선택 항목에 체크를 두고 v-model을 바꾼다', async () => {
    const holder = mountHolder({
      showSelected: true,
      modelValue: 'edit',
      'onUpdate:modelValue': (value: unknown) => holder.setProps({ modelValue: value }),
    })
    await open(holder)
    const radios = () => [...document.querySelectorAll('[role="menuitemradio"]')]
    expect(radios().map((item) => item.getAttribute('aria-checked'))).toEqual([
      'true',
      'false',
      'false',
    ])
    ;(radios()[2] as HTMLElement).click()
    await flushPromises()
    expect(holder.props('modelValue')).toBe('delete')
    expect(holder.emitted('click-menu')).toEqual([[items[2]]])
  })

  it('side로 목록을 펼칠 쪽을 정한다(기본 아래)', async () => {
    await open(mountHolder())
    expect(document.querySelector('.x-drop-holder__menu')?.getAttribute('data-side')).toBe('bottom')
    wrapper?.unmount()
    document.body.innerHTML = ''

    await open(mountHolder({ side: 'right' }))
    expect(document.querySelector('.x-drop-holder__menu')?.getAttribute('data-side')).toBe('right')
  })

  it('#header와 #menu 슬롯을 그린다', async () => {
    wrapper = mount(XDropHolder, {
      attachTo: document.body,
      props: { items },
      slots: {
        default: () => h('button', { type: 'button', class: 'trigger' }, '열기'),
        header: () => h('p', { class: 'head' }, '머리'),
        menu: ({ items: list }: { items: unknown[] }) =>
          h('p', { class: 'custom' }, `${list.length}개`),
      },
    })
    await open(wrapper)
    expect(document.querySelector('.x-drop-holder__header .head')?.textContent).toBe('머리')
    expect(document.querySelector('.custom')?.textContent).toBe('3개')
    expect(document.querySelector('[role="menuitem"]')).toBeNull()
  })
})
