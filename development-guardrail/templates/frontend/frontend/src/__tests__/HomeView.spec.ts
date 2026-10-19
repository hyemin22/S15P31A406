import { describe, it, expect } from 'vitest'

import { mount } from '@vue/test-utils'
import HomeView from '../views/HomeView.vue'

describe('HomeView', () => {
  it('첫 화면 제목을 렌더링한다', () => {
    const wrapper = mount(HomeView)
    expect(wrapper.text()).toContain('GSCode 앱')
  })
})
