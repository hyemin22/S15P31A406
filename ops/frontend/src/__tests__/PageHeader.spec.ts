import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import PageHeader from '@/components/common/PageHeader.vue'

function mountHeader(options: { breadcrumbs?: boolean; actions?: boolean }) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', name: 'service-list', component: { template: '<div />' } }],
  })
  return mount(PageHeader, {
    props: {
      title: '서비스',
      breadcrumbs: options.breadcrumbs
        ? [{ label: '운영 현황', to: { name: 'service-list' } }]
        : [],
    },
    slots: {
      description: '<span class="desc">설명</span>',
      ...(options.actions ? { actions: '<button class="act">동작</button>' } : {}),
    },
    global: { plugins: [router] },
  })
}

describe('PageHeader', () => {
  it('버튼과 위치 표시가 둘 다 있으면 위치는 제목 줄에, 버튼은 그 아래 줄(설명 오른쪽)에 둔다', () => {
    const wrapper = mountHeader({ breadcrumbs: true, actions: true })

    expect(wrapper.find('.x-header .x-header__breadcrumb').text()).toContain('운영 현황')
    expect(wrapper.find('.x-header .act').exists()).toBe(false)
    expect(wrapper.find('.page-header__sub .page-header__actions .act').exists()).toBe(true)
    expect(wrapper.find('.page-header__sub .desc').exists()).toBe(true)
  })

  it('버튼만 있으면 지금처럼 제목 줄 오른쪽에 둔다', () => {
    const wrapper = mountHeader({ actions: true })

    expect(wrapper.find('.x-header__end .act').exists()).toBe(true)
    expect(wrapper.find('.page-header__sub').exists()).toBe(false)
    expect(wrapper.find('.page-header__description .desc').exists()).toBe(true)
  })

  it('위치 표시만 있으면 버튼 줄을 만들지 않는다', () => {
    const wrapper = mountHeader({ breadcrumbs: true })

    expect(wrapper.find('.x-header__breadcrumb').exists()).toBe(true)
    expect(wrapper.find('.page-header__sub').exists()).toBe(false)
  })
})
