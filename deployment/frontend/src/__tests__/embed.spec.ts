import { afterEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import {
  EMBED_FRAME_CLASS,
  EMBED_HEIGHT_MESSAGE,
  EMBED_VIEWPORT_MESSAGE,
  installEmbedFrame,
  openLeavingEmbedInNewTab,
} from '../router/embed'

const Empty = { template: '<div />' }

function embedRouter(open: (url: string) => void) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/embed/apps/:projectId', name: 'embed', component: Empty, meta: { embed: true } },
      { path: '/apps/:projectId/view', name: 'viewer', component: Empty },
      { path: '/dashboard', name: 'dashboard', component: Empty },
    ],
  })
  openLeavingEmbedInNewTab(router, open)
  return router
}

// 운영 관리 서비스 상세의 「앱 상세」 탭(S15P31A406-497)
describe('openLeavingEmbedInNewTab', () => {
  it('embed 화면에서 다른 화면으로 가면 iframe 안에서 옮기지 않고 새 탭으로 연다', async () => {
    const open = vi.fn<(url: string) => void>()
    const router = embedRouter(open)
    await router.push('/embed/apps/3')

    await router.push('/apps/3/view')

    expect(open).toHaveBeenCalledWith('/apps/3/view')
    expect(router.currentRoute.value.name).toBe('embed')
  })

  it('embed 화면이 아니면 평소처럼 옮긴다', async () => {
    const open = vi.fn<(url: string) => void>()
    const router = embedRouter(open)
    await router.push('/dashboard')

    await router.push('/apps/3/view')

    expect(open).not.toHaveBeenCalled()
    expect(router.currentRoute.value.name).toBe('viewer')
  })
})

// 운영 관리 「앱 상세」 탭 iframe을 내용 높이에 맞추고 대화상자를 보이는 영역 가운데에(S15P31A406-497)
describe('installEmbedFrame', () => {
  const OPS = 'https://ops.example.invalid'
  const root = document.documentElement
  let resize: (() => void) | null = null
  let uninstall: () => void = () => {}

  /** iframe 안처럼 window.parent를 바꾸고, 문서 높이와 ResizeObserver를 흉내 냅니다. */
  function inFrame(height: { value: number }) {
    const parent = { postMessage: vi.fn<(message: unknown, origin: string) => void>() }
    vi.spyOn(window, 'parent', 'get').mockReturnValue(parent as unknown as Window)
    vi.spyOn(root, 'getBoundingClientRect').mockImplementation(
      () => ({ height: height.value }) as DOMRect,
    )
    vi.stubGlobal(
      'ResizeObserver',
      class {
        constructor(callback: () => void) {
          resize = callback
        }
        observe() {}
        disconnect() {}
      },
    )
    return parent
  }

  afterEach(() => {
    uninstall()
    resize = null
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('iframe 안이면 문서 높이가 바뀔 때마다 운영 관리 출처로만 알리고 iframe 안 스크롤을 숨긴다', () => {
    const height = { value: 900.4 }
    const parent = inFrame(height)

    uninstall = installEmbedFrame(3, OPS)

    expect(root.classList.contains(EMBED_FRAME_CLASS)).toBe(true)
    expect(parent.postMessage).toHaveBeenLastCalledWith(
      { type: EMBED_HEIGHT_MESSAGE, projectId: 3, height: 901 },
      OPS,
    )
    height.value = 1500
    resize?.()
    expect(parent.postMessage).toHaveBeenLastCalledWith(
      { type: EMBED_HEIGHT_MESSAGE, projectId: 3, height: 1500 },
      OPS,
    )
    // 높이가 그대로면 다시 알리지 않습니다.
    resize?.()
    expect(parent.postMessage).toHaveBeenCalledTimes(2)

    uninstall()
    expect(root.classList.contains(EMBED_FRAME_CLASS)).toBe(false)
  })

  it('iframe 안이 아니거나 운영 관리 주소가 없으면 아무것도 하지 않는다', () => {
    const postMessage = vi.spyOn(window, 'postMessage')
    uninstall = installEmbedFrame(3, OPS)
    expect(root.classList.contains(EMBED_FRAME_CLASS)).toBe(false)
    expect(postMessage).not.toHaveBeenCalled()

    const parent = inFrame({ value: 900 })
    uninstall = installEmbedFrame(3, '')
    expect(root.classList.contains(EMBED_FRAME_CLASS)).toBe(false)
    expect(parent.postMessage).not.toHaveBeenCalled()
  })

  it('운영 관리 출처에서 온 보이는 영역만 CSS 변수로 넣고, 다른 출처나 잘못된 값은 무시한다', () => {
    inFrame({ value: 900 })
    uninstall = installEmbedFrame(3, OPS)
    const viewport = { type: EMBED_VIEWPORT_MESSAGE, top: 320, height: 700 }

    window.dispatchEvent(
      new MessageEvent('message', { origin: 'https://evil.example.invalid', data: viewport }),
    )
    window.dispatchEvent(
      new MessageEvent('message', { origin: OPS, data: { ...viewport, height: 'big' } }),
    )
    expect(root.style.getPropertyValue('--gscode-embed-top')).toBe('')

    window.dispatchEvent(new MessageEvent('message', { origin: OPS, data: viewport }))
    expect(root.style.getPropertyValue('--gscode-embed-top')).toBe('320px')
    expect(root.style.getPropertyValue('--gscode-embed-height')).toBe('700px')

    uninstall()
    expect(root.style.getPropertyValue('--gscode-embed-top')).toBe('')
  })
})
