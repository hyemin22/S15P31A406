import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import AppDetailFrame from '@/components/service/AppDetailFrame.vue'

enableAutoUnmount(afterEach)

const PORTAL = 'https://portal.example.invalid'
const Empty = { template: '<div />' }

async function mountFrame() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/services/:projectId', name: 'service-detail', component: Empty },
      { path: '/services', name: 'service-list', component: Empty },
    ],
  })
  await router.push('/services/12?view=app')
  const wrapper = mount(AppDetailFrame, {
    props: { projectId: 12, appName: '데이터 API' },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  const iframe = wrapper.get('iframe').element as HTMLIFrameElement
  const postMessage = vi.fn<(message: unknown, origin: string) => void>()
  vi.spyOn(iframe, 'contentWindow', 'get').mockReturnValue({ postMessage } as unknown as Window)
  return { wrapper, iframe, postMessage }
}

function fromPortal(data: unknown, origin = PORTAL) {
  window.dispatchEvent(new MessageEvent('message', { origin, data }))
}

// 앱 상세 탭 iframe을 내용 높이에 맞추고 대화상자를 보이는 영역 가운데에(S15P31A406-497)
describe('AppDetailFrame', () => {
  beforeEach(() => vi.stubEnv('VITE_PORTAL_URL', PORTAL))
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('포털 출처 · 같은 앱의 높이 알림으로만 iframe 높이를 바꾼다', async () => {
    const { iframe } = await mountFrame()
    expect(iframe.style.height).toBe('')

    const resized = { type: 'gscode:embed-height', projectId: 12, height: 2400 }
    fromPortal(resized, 'https://evil.example.invalid')
    fromPortal({ ...resized, projectId: 99 })
    fromPortal({ ...resized, height: 0 })
    fromPortal({ ...resized, height: '2400' })
    await flushPromises()
    expect(iframe.style.height).toBe('')

    fromPortal(resized)
    await flushPromises()
    expect(iframe.style.height).toBe('2400px')
    expect(iframe.style.minHeight).toBe('0px')
  })

  it('iframe 안에서 보이는 영역을 포털 출처로 보낸다(load · 스크롤 · 높이 변경)', async () => {
    const { iframe, postMessage } = await mountFrame()
    vi.spyOn(window, 'innerHeight', 'get').mockReturnValue(800)
    const rect = { top: 200, bottom: 2600 }
    vi.spyOn(iframe, 'getBoundingClientRect').mockImplementation(() => rect as DOMRect)

    iframe.dispatchEvent(new Event('load'))
    expect(postMessage).toHaveBeenLastCalledWith(
      { type: 'gscode:embed-viewport', top: 0, height: 600 },
      PORTAL,
    )

    // 페이지를 아래로 내려 iframe 위쪽이 화면 밖으로 나간 상태
    rect.top = -1000
    rect.bottom = 1400
    window.dispatchEvent(new Event('scroll'))
    expect(postMessage).toHaveBeenLastCalledWith(
      { type: 'gscode:embed-viewport', top: 1000, height: 800 },
      PORTAL,
    )

    postMessage.mockClear()
    fromPortal({ type: 'gscode:embed-height', projectId: 12, height: 2400 })
    await flushPromises()
    expect(postMessage).toHaveBeenCalledWith(
      { type: 'gscode:embed-viewport', top: 1000, height: 800 },
      PORTAL,
    )
  })

  // 앱 상세 탭 iframe 로딩 중 가운데 스피너(S15P31A406-497)
  it('포털 출처 · 같은 앱의 첫 높이 알림을 받을 때까지 스피너를 띄운다', async () => {
    const { wrapper } = await mountFrame()
    const spinner = () => wrapper.find('.app-detail-frame__loading [role="status"]')
    expect(spinner().text()).toBe('앱 상세를 불러오는 중')

    const resized = { type: 'gscode:embed-height', projectId: 12, height: 2400 }
    fromPortal(resized, 'https://evil.example.invalid')
    fromPortal({ ...resized, projectId: 99 })
    await flushPromises()
    expect(spinner().exists()).toBe(true)

    fromPortal(resized)
    await flushPromises()
    expect(spinner().exists()).toBe(false)
  })

  it('iframe load 뒤 높이 알림이 없어도 3초 뒤 스피너를 걷고, 다른 앱으로 바뀌면 다시 띄운다', async () => {
    vi.useFakeTimers()
    try {
      const { wrapper, iframe } = await mountFrame()
      const spinner = () => wrapper.find('.app-detail-frame__loading')

      vi.advanceTimersByTime(5000)
      await flushPromises()
      expect(spinner().exists()).toBe(true)

      iframe.dispatchEvent(new Event('load'))
      vi.advanceTimersByTime(2999)
      await flushPromises()
      expect(spinner().exists()).toBe(true)
      vi.advanceTimersByTime(1)
      await flushPromises()
      expect(spinner().exists()).toBe(false)

      await wrapper.setProps({ projectId: 13 })
      expect(spinner().exists()).toBe(true)
    } finally {
      vi.useRealTimers()
    }
  })

  it('포털 주소가 없어 안내를 보일 때는 스피너를 띄우지 않는다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    const wrapper = mount(AppDetailFrame, {
      props: { projectId: 12, appName: '데이터 API' },
      global: { plugins: [createRouter({ history: createMemoryHistory(), routes: [] })] },
    })
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.find('.x-spinner').exists()).toBe(false)
    expect(wrapper.get('[role="status"]').text()).toContain('VITE_PORTAL_URL')
  })
})
