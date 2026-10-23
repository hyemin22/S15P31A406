import { describe, it, expect, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'

import App from '../App.vue'
import router from '../router'
import type * as serviceApi from '@/api/service'

// 운영 현황은 실제 API를 부르므로 응답을 바꿔 둡니다. 서비스 상세는 아직 표본 데이터를 그대로 씁니다.
vi.mock('@/api/service', async (importOriginal) => ({
  ...(await importOriginal<typeof serviceApi>()),
  getOverviewSummary: vi.fn<typeof serviceApi.getOverviewSummary>(async () => ({
    total: 0,
    running: { count: 0, reviewing: 0 },
    unhealthy: { count: 0, unknown: 0 },
    inactive: 0,
    stopped: { count: 0, stopped: 0, archived: 0 },
    lifecycleHalted: { halted: false, gapDates: [] },
    checkedAt: '2026-10-19T14:02:00+09:00',
  })),
  getServiceList: vi.fn<typeof serviceApi.getServiceList>(async () => ({
    items: [],
    page: 1,
    totalCount: 0,
  })),
}))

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
