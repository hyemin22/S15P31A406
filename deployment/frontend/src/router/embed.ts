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
