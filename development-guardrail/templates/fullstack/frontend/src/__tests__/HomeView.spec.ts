import { afterEach, describe, it, expect, vi } from 'vitest'

import { flushPromises, mount } from '@vue/test-utils'
import HomeView from '../views/HomeView.vue'

function stubFetch(response: Response) {
  const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(response)
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

describe('HomeView', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('/api/v1/samples 응답을 표로 보여 준다', async () => {
    const fetchMock = stubFetch(
      Response.json({ data: [{ sampleId: 1, name: '첫 번째 샘플', description: '설명' }] }),
    )

    const wrapper = mount(HomeView)
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith('/api/v1/samples', expect.anything())
    expect(wrapper.text()).toContain('첫 번째 샘플')
  })

  it('API 호출이 실패하면 안내 문구를 보여 준다', async () => {
    stubFetch(new Response(null, { status: 500 }))

    const wrapper = mount(HomeView)
    await flushPromises()

    expect(wrapper.text()).toContain('샘플 데이터를 불러오지 못했습니다')
  })

  it('로그인이 끝나 401을 받으면 오류 대신 다시 로그인한다', async () => {
    const reload = vi.fn<() => void>()
    sessionStorage.clear()
    vi.stubGlobal('location', { ...window.location, reload })
    stubFetch(Response.json({ error: { code: 'ERR-COMMON-02' } }, { status: 401 }))

    const wrapper = mount(HomeView)
    await flushPromises()

    expect(reload).toHaveBeenCalledOnce()
    expect(wrapper.text()).not.toContain('샘플 데이터를 불러오지 못했습니다')
  })
})
