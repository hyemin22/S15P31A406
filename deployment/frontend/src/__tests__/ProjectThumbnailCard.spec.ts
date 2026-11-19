// 썸네일(PROJ-12~15) 화면 테스트입니다. 인증된 사용자 상태에서 이미지 받기·올리기·지우기·자동 촬영 요청을 확인합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ProjectDetail } from '../api/project'
import AppThumbnail from '../components/project/AppThumbnail.vue'
import ProjectThumbnailCard from '../components/project/ProjectThumbnailCard.vue'
import { clearThumbnailCache } from '../lib/thumbnails'

const URL_V1 = '/api/v1/projects/3/thumbnail?v=manual-1'

const PROJECT = {
  projectId: 3,
  name: '판매량 대시보드',
  thumbnailUrl: URL_V1,
} as ProjectDetail

function imageResponse(): Response {
  return new Response(new Blob([new Uint8Array([1, 2, 3])], { type: 'image/png' }), {
    status: 200,
    headers: { 'Content-Type': 'image/png' },
  })
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

let objectUrls = 0

beforeEach(() => {
  objectUrls = 0
  clearThumbnailCache()
  // jsdom에는 blob 주소 만들기가 없어 번호를 붙인 가짜 주소를 돌려줍니다.
  URL.createObjectURL = () => `blob:thumb-${++objectUrls}`
  URL.revokeObjectURL = () => {}
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

async function choose(wrapper: ReturnType<typeof mount>, file: File) {
  const input = wrapper.find<HTMLInputElement>('[data-testid=thumbnail-input]')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
}

describe('AppThumbnail', () => {
  it('토큰을 붙여 이미지를 받아 보여 주고, 같은 주소는 다시 받지 않는다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => imageResponse())
    vi.stubGlobal('fetch', fetchMock)

    const first = mount(AppThumbnail, { props: { url: URL_V1, name: '판매량' } })
    const second = mount(AppThumbnail, { props: { url: URL_V1, name: '판매량' } })
    await flushPromises()

    expect(first.find('img').attributes('src')).toBe('blob:thumb-1')
    expect(first.find('img').attributes('alt')).toBe('판매량 화면')
    expect(second.find('img').attributes('src')).toBe('blob:thumb-1')
    expect(fetchMock).toHaveBeenCalledTimes(1)
    const [input, init] = fetchMock.mock.calls[0]!
    expect(String(input)).toBe(URL_V1)
    expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer test-access-token')
  })

  it('썸네일이 없거나 받지 못하면 기본 그림을 보여 준다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () =>
        jsonResponse(403, { error: { code: 'ERR-COMMON-03', message: '권한 없음' } }),
      ),
    )

    const none = mount(AppThumbnail, { props: { url: null, name: '판매량' } })
    const denied = mount(AppThumbnail, { props: { url: URL_V1, name: '판매량' } })
    await flushPromises()

    expect(none.find('img').exists()).toBe(false)
    expect(none.find('[data-testid=app-thumbnail-placeholder]').exists()).toBe(true)
    expect(denied.find('img').exists()).toBe(false)
    expect(denied.find('[data-testid=app-thumbnail-placeholder]').exists()).toBe(true)
  })

  it('화면에 닿기 전에는 이미지를 받지 않고, 닿으면 받아서 지연 로딩으로 보여 준다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => imageResponse())
    vi.stubGlobal('fetch', fetchMock)
    let notify: IntersectionObserverCallback = () => {}
    const disconnect = vi.fn<() => void>()
    vi.stubGlobal(
      'IntersectionObserver',
      class {
        constructor(callback: IntersectionObserverCallback) {
          notify = callback
        }
        observe() {}
        disconnect = disconnect
      },
    )

    const wrapper = mount(AppThumbnail, { props: { url: URL_V1, name: '판매량' } })
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid=app-thumbnail-placeholder]').exists()).toBe(true)

    notify([{ isIntersecting: true } as IntersectionObserverEntry], {} as IntersectionObserver)
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(disconnect).toHaveBeenCalled()
    const img = wrapper.find('img')
    expect(img.attributes('src')).toBe('blob:thumb-1')
    expect(img.attributes('loading')).toBe('lazy')
    expect(img.attributes('decoding')).toBe('async')
  })
})

describe('ProjectThumbnailCard', () => {
  it('고를 수 있는 사람만 올리기·지우기 버튼을 본다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => imageResponse()),
    )

    const viewer = mount(ProjectThumbnailCard, { props: { project: PROJECT, canEdit: false } })
    await flushPromises()

    expect(viewer.find('[data-testid=thumbnail-input]').exists()).toBe(false)
    expect(viewer.findAll('button')).toHaveLength(0)
  })

  it('이미지를 고르면 multipart로 올리고 새 주소를 알린다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (_input, init) =>
      init?.method === 'PUT'
        ? jsonResponse(200, { data: { thumbnailUrl: '/api/v1/projects/3/thumbnail?v=manual-2' } })
        : imageResponse(),
    )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(ProjectThumbnailCard, {
      props: { project: { ...PROJECT, thumbnailUrl: null }, canEdit: true },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('이미지 올리기')

    await choose(wrapper, new File([new Uint8Array([1])], 'shot.png', { type: 'image/png' }))

    const put = fetchMock.mock.calls.find(([, init]) => init?.method === 'PUT')!
    expect(String(put[0])).toBe('/api/v1/projects/3/thumbnail')
    expect((put[1]!.body as FormData).get('file')).toBeInstanceOf(File)
    expect(wrapper.emitted('changed')).toEqual([['/api/v1/projects/3/thumbnail?v=manual-2']])
  })

  it('형식이 다르거나 2MB를 넘으면 보내지 않고 이유를 보여 준다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => imageResponse())
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(ProjectThumbnailCard, {
      props: { project: { ...PROJECT, thumbnailUrl: null }, canEdit: true },
    })
    await flushPromises()

    await choose(wrapper, new File(['<svg/>'], 'a.svg', { type: 'image/svg+xml' }))
    expect(wrapper.find('[role=alert]').text()).toBe('PNG, JPG, WebP 이미지만 올릴 수 있습니다.')

    await choose(
      wrapper,
      new File([new Uint8Array(2 * 1024 * 1024 + 1)], 'big.jpg', { type: 'image/jpeg' }),
    )
    expect(wrapper.find('[role=alert]').text()).toBe('2MB 이하인 이미지만 올릴 수 있습니다.')
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('서버가 거절하면 서버의 이유를 보여 준다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () =>
        jsonResponse(400, {
          error: {
            code: 'ERR-PROJ-09',
            message: '썸네일은 PNG, JPG, WebP 이미지만 올릴 수 있습니다.',
          },
        }),
      ),
    )
    const wrapper = mount(ProjectThumbnailCard, {
      props: { project: { ...PROJECT, thumbnailUrl: null }, canEdit: true },
    })

    await choose(wrapper, new File([new Uint8Array([1])], 'fake.png', { type: 'image/png' }))

    expect(wrapper.find('[role=alert]').text()).toBe(
      '썸네일은 PNG, JPG, WebP 이미지만 올릴 수 있습니다.',
    )
    expect(wrapper.emitted('changed')).toBeUndefined()
  })

  it('지우기를 확인하면 지우고 빈 주소를 알린다', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (_input, init) =>
      init?.method === 'DELETE' ? new Response(null, { status: 204 }) : imageResponse(),
    )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(ProjectThumbnailCard, {
      props: { project: PROJECT, canEdit: true },
      attachTo: document.body,
    })
    await flushPromises()
    expect(wrapper.text()).toContain('이미지 바꾸기')

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '지우기')!
      .trigger('click')
    await flushPromises()
    const confirm = [
      ...document.querySelectorAll<HTMLButtonElement>('[role=alertdialog] button'),
    ].find((b) => b.textContent?.trim() === '지우기')!
    confirm.click()
    await flushPromises()

    const removed = fetchMock.mock.calls.find(([, init]) => init?.method === 'DELETE')!
    expect(String(removed[0])).toBe('/api/v1/projects/3/thumbnail')
    expect(wrapper.emitted('changed')).toEqual([[null]])
  })
})

describe('ProjectThumbnailCard 자동으로 찍기', () => {
  const CAPTURABLE = {
    ...PROJECT,
    developImageName: 'apps/sales@sha256:1',
    thumbnailCaptureEnabled: true,
  } as ProjectDetail
  const URL_V2 = '/api/v1/projects/3/thumbnail?v=auto-2'

  function captureButton(wrapper: ReturnType<typeof mount>) {
    return wrapper.find<HTMLButtonElement>('[data-testid=thumbnail-capture]')
  }

  /** 촬영 요청(PROJ-15)과 상세 다시 읽기(PROJ-02)를 흉내 냅니다. 상세는 [detailUrl]이 돌려주는 썸네일 주소를 씁니다. */
  function stubCapture(detailUrl: () => string | null) {
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const url = String(input)
      if (init?.method === 'POST') return jsonResponse(202, { data: { requestId: '3-abc' } })
      if (url === '/api/v1/projects/3') {
        return jsonResponse(200, { data: { ...CAPTURABLE, thumbnailUrl: detailUrl() } })
      }
      return imageResponse()
    })
    vi.stubGlobal('fetch', fetchMock)
    return {
      fetchMock,
      posts: () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST'),
      detailReads: () =>
        fetchMock.mock.calls.filter(([input]) => String(input) === '/api/v1/projects/3'),
    }
  }

  it('촬영 기능이 꺼져 있거나 확인용 배포가 없으면 누를 수 없고 이유를 알린다', async () => {
    const { fetchMock } = stubCapture(() => URL_V1)
    const off = mount(ProjectThumbnailCard, {
      props: { project: { ...CAPTURABLE, thumbnailCaptureEnabled: false }, canEdit: true },
    })
    const notDeployed = mount(ProjectThumbnailCard, {
      props: { project: { ...CAPTURABLE, developImageName: null }, canEdit: true },
    })
    await flushPromises()

    for (const [wrapper, reason] of [
      [off, '화면 자동 촬영이 준비되지 않았습니다.'],
      [notDeployed, '확인용 배포 뒤에 찍을 수 있습니다.'],
    ] as const) {
      const button = wrapper.findAll('button').find((b) => b.text() === '자동으로 찍기')!
      expect(button.attributes('aria-disabled')).toBe('true')
      expect(wrapper.text()).toContain(reason)
      await button.trigger('click')
    }
    await flushPromises()
    expect(fetchMock.mock.calls.some(([, init]) => init?.method === 'POST')).toBe(false)
  })

  it('누르면 한 번만 요청하고, 몇 번 다시 읽어 바뀐 이미지를 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    let current: string | null = URL_V1
    const { posts, detailReads } = stubCapture(() => current)
    const wrapper = mount(ProjectThumbnailCard, { props: { project: CAPTURABLE, canEdit: true } })
    await flushPromises()

    await captureButton(wrapper).trigger('click')
    await captureButton(wrapper).trigger('click')
    await flushPromises()

    expect(posts()).toHaveLength(1)
    expect(String(posts()[0]![0])).toBe('/api/v1/projects/3/thumbnail/capture')
    expect(wrapper.find('[role=status]').text()).toBe(
      '촬영을 요청했습니다. 1~2분 뒤 이미지가 바뀝니다.',
    )
    expect(captureButton(wrapper).element.disabled).toBe(true)
    expect(captureButton(wrapper).text()).toBe('촬영하고 있습니다')

    await vi.advanceTimersByTimeAsync(20_000)
    expect(detailReads()).toHaveLength(1)
    expect(wrapper.emitted('changed')).toBeUndefined()

    current = URL_V2
    await vi.advanceTimersByTimeAsync(20_000)
    expect(detailReads()).toHaveLength(2)
    expect(wrapper.emitted('changed')).toEqual([[URL_V2]])
    expect(wrapper.find('[role=status]').exists()).toBe(false)
    expect(captureButton(wrapper).element.disabled).toBe(false)
  })

  it('정해진 횟수만 다시 읽고 멈춘 뒤 「다시 확인」으로 한 번 더 읽는다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const { detailReads } = stubCapture(() => URL_V1)
    const wrapper = mount(ProjectThumbnailCard, { props: { project: CAPTURABLE, canEdit: true } })
    await flushPromises()

    await captureButton(wrapper).trigger('click')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(20_000 * 10)

    expect(detailReads()).toHaveLength(6)
    expect(wrapper.find('[role=status]').text()).toContain('아직 이미지가 바뀌지 않았습니다.')
    expect(captureButton(wrapper).element.disabled).toBe(false)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '다시 확인')!
      .trigger('click')
    await vi.advanceTimersByTimeAsync(20_000 * 10)
    expect(detailReads()).toHaveLength(7)
  })

  it('서버가 거절하면 서버의 이유를 보여 주고 다시 누를 수 있다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async (_input, init) =>
        init?.method === 'POST'
          ? jsonResponse(429, {
              error: {
                code: 'ERR-PROJ-13',
                message: '방금 화면 촬영을 요청했습니다. 잠시 뒤 다시 시도해 주세요.',
              },
            })
          : imageResponse(),
      ),
    )
    const wrapper = mount(ProjectThumbnailCard, { props: { project: CAPTURABLE, canEdit: true } })
    await flushPromises()

    await captureButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe(
      '방금 화면 촬영을 요청했습니다. 잠시 뒤 다시 시도해 주세요.',
    )
    expect(wrapper.find('[role=status]').exists()).toBe(false)
    expect(captureButton(wrapper).element.disabled).toBe(false)
  })
})
