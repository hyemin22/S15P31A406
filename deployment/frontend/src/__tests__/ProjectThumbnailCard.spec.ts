// 썸네일(PROJ-12~14) 화면 테스트입니다. 인증된 사용자 상태에서 이미지 받기·올리기·지우기를 확인합니다.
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
