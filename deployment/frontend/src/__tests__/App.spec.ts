import { describe, it, expect } from 'vitest'

import { mount } from '@vue/test-utils'
import App from '../App.vue'

describe('App', () => {
  it('제목과 shadcn-vue 버튼을 렌더링한다', () => {
    const wrapper = mount(App)
    expect(wrapper.text()).toContain('GSCode 배포 플랫폼')
    expect(wrapper.find('button').text()).toBe('시작하기')
  })
})
