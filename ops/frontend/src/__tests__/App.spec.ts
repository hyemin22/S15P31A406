import { describe, it, expect } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'

import App from '../App.vue'
import router from '../router'

describe('App', () => {
  it('홈 경로에서 운영 관리 화면을 보여준다', async () => {
    router.push('/')
    await router.isReady()

    const wrapper = mount(App, {
      global: { plugins: [router, createPinia()] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('GSCode 운영 관리')
  })
})
