import { describe, it, expect } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'

import App from '../App.vue'
import router from '../router'

async function mountAt(path: string) {
  router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    global: { plugins: [router, createPinia()] },
  })
  await flushPromises()
  return wrapper
}

describe('App', () => {
  it('홈 경로에 들어오면 운영 현황 화면으로 이동한다', async () => {
    const wrapper = await mountAt('/')

    expect(router.currentRoute.value.name).toBe('service-list')
    expect(wrapper.find('h2').text()).toBe('운영 현황')
  })

  it('운영 현황에서 장애 요약을 누르면 장애 서비스만 보여준다', async () => {
    const wrapper = await mountAt('/services')

    const unhealthy = wrapper.findAll('button').find((b) => b.text().startsWith('장애'))
    await unhealthy?.trigger('click')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(1)
    expect(rows[0]?.text()).toContain('데이터 API')
  })

  it('서비스 상세 경로에서 서비스 이름과 상태를 보여준다', async () => {
    const wrapper = await mountAt('/services/1')

    expect(wrapper.find('h2').text()).toBe('데이터 API')
    expect(wrapper.text()).toContain('장애')
  })

  it('비활성 서비스 경로는 상세 화면이 아닌 비활성 서비스 화면으로 간다', async () => {
    const wrapper = await mountAt('/services/inactive')

    expect(router.currentRoute.value.name).toBe('inactive-services')
    expect(wrapper.find('h2').text()).toBe('비활성 서비스')
  })
})
