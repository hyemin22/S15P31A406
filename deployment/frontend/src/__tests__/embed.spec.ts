import { describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { openLeavingEmbedInNewTab } from '../router/embed'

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

// 운영 관리 서비스 상세의 「앱 상세」 탭(S15P31A406-494)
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
