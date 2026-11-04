// 운영 관리 서비스 상세의 「앱 상세」 탭이 iframe으로 여는 화면(S15P31A406-497). 메뉴 · 헤더 없이 앱 상세만 그립니다.
import type { Router } from 'vue-router'
import { opsUrl } from './movedToOps'

/** iframe을 연 운영 관리에 앱을 지웠다고 알릴 때의 메시지 종류입니다. 운영 관리(AppDetailFrame)가 같은 값을 받습니다. */
export const APP_DELETED_MESSAGE = 'gscode:app-deleted'

/**
 * embed 화면에서 다른 포털 화면으로 가는 링크는 iframe 안에서 옮기지 않고 새 탭으로 엽니다.
 * iframe 안에서는 포털 메뉴 · 헤더가 없어 돌아올 길이 없기 때문입니다.
 */
export function openLeavingEmbedInNewTab(
  router: Router,
  open: (url: string) => void = (url) => window.open(url, '_blank', 'noopener'),
) {
  router.beforeEach((to, from) => {
    if (!from.meta.embed || to.meta.embed) return true
    open(router.resolve(to).href)
    return false
  })
}

/** iframe을 연 운영 관리에 앱을 지웠다고 알립니다. 운영 관리 주소가 없거나 iframe 안이 아니면 알리지 않습니다. */
export function notifyOpsAppDeleted(projectId: number, base?: string) {
  const ops = opsUrl('/', base)
  if (!ops || window.parent === window) return
  window.parent.postMessage({ type: APP_DELETED_MESSAGE, projectId }, new URL(ops).origin)
}

/** iframe을 연 운영 관리에 문서 높이를 알릴 때의 메시지 종류입니다. 운영 관리(AppDetailFrame)가 같은 값을 받습니다. */
export const EMBED_HEIGHT_MESSAGE = 'gscode:embed-height'
/** 운영 관리가 iframe 안에서 지금 보이는 영역을 알릴 때의 메시지 종류입니다. 운영 관리(AppDetailFrame)가 같은 값을 보냅니다. */
export const EMBED_VIEWPORT_MESSAGE = 'gscode:embed-viewport'
/** 운영 관리 iframe 안의 embed 화면일 때 html에 붙는 클래스입니다. 스타일은 assets/embed.css에 있습니다. */
export const EMBED_FRAME_CLASS = 'gscode-embed-frame'

/**
 * 운영 관리 iframe 안의 embed 화면을 운영 관리와 맞춥니다. 운영 관리 주소가 없거나 iframe 안이 아니면 아무것도 하지 않습니다.
 * - 문서 높이가 바뀔 때마다 운영 관리에 알려 운영 관리가 iframe 높이를 내용에 맞춥니다. iframe 안에는 스크롤을 두지 않습니다.
 * - 운영 관리가 알려 준 보이는 영역을 CSS 변수(--gscode-embed-top, --gscode-embed-height)에 넣어 대화상자를 그 가운데에 띄웁니다.
 * 돌려준 함수를 부르면 원래대로 돌립니다.
 */
export function installEmbedFrame(projectId: number, base?: string): () => void {
  const ops = opsUrl('/', base)
  if (!ops || window.parent === window) return () => {}
  const opsOrigin = new URL(ops).origin
  const root = document.documentElement
  root.classList.add(EMBED_FRAME_CLASS)

  let lastHeight = 0
  function notifyHeight() {
    const height = Math.ceil(root.getBoundingClientRect().height)
    if (height <= 0 || height === lastHeight) return
    lastHeight = height
    window.parent.postMessage({ type: EMBED_HEIGHT_MESSAGE, projectId, height }, opsOrigin)
  }
  const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(notifyHeight)
  observer?.observe(root)
  notifyHeight()

  function onMessage(event: MessageEvent) {
    if (event.origin !== opsOrigin) return
    const data: unknown = event.data
    if (
      typeof data === 'object' &&
      data !== null &&
      'type' in data &&
      data.type === EMBED_VIEWPORT_MESSAGE &&
      'top' in data &&
      'height' in data &&
      typeof data.top === 'number' &&
      typeof data.height === 'number' &&
      Number.isFinite(data.top) &&
      Number.isFinite(data.height) &&
      data.top >= 0 &&
      data.height > 0
    ) {
      root.style.setProperty('--gscode-embed-top', `${data.top}px`)
      root.style.setProperty('--gscode-embed-height', `${data.height}px`)
    }
  }
  window.addEventListener('message', onMessage)

  return () => {
    observer?.disconnect()
    window.removeEventListener('message', onMessage)
    root.classList.remove(EMBED_FRAME_CLASS)
    root.style.removeProperty('--gscode-embed-top')
    root.style.removeProperty('--gscode-embed-height')
  }
}
