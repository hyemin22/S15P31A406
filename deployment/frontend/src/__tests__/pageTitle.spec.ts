import { describe, expect, it } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import router from '@/router'
import { pageTitle, trackPageTitle } from '@/router/title'

describe('page title', () => {
  it('화면 이름 뒤에 서비스 이름을 붙이고, 이름이 없으면 서비스 이름만 쓴다', () => {
    expect(pageTitle('앱 스토어')).toBe('앱 스토어 | GSCode 배포 포털')
    expect(pageTitle()).toBe('GSCode 배포 포털')
  })

  it('오류 화면을 빼고 이름이 있는 화면은 모두 제목을 정한다', () => {
    // 접근 불가(/forbidden)는 오류 화면(ErrorView)을 그대로 보여 주므로 오류 화면 제목을 씁니다.
    const missing = router
      .getRoutes()
      .filter((route) => route.name && !route.redirect && !route.meta.publicError)
      .filter((route) => route.name !== 'forbidden' && !route.meta.title)
      .map((route) => String(route.name))
    expect(missing).toEqual([])
    expect(router.resolve('/apps/7').meta.title).toBe('앱 상세')
  })

  it('이동을 마친 화면의 제목으로 바꾸고, 오류 화면과 막힌 이동은 제목을 두고 간다', async () => {
    const screen = { render: () => null }
    const testRouter = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/approvals', component: screen, meta: { title: '배포 승인' } },
        { path: '/blocked', component: screen, meta: { title: '막힌 화면' } },
        { path: '/errors/404', component: screen, meta: { publicError: true } },
        { path: '/untitled', component: screen },
      ],
    })
    testRouter.beforeEach((to) => to.path !== '/blocked')
    trackPageTitle(testRouter)

    await testRouter.push('/approvals')
    expect(document.title).toBe('배포 승인 | GSCode 배포 포털')
    await testRouter.push('/blocked')
    expect(document.title).toBe('배포 승인 | GSCode 배포 포털')
    await testRouter.push('/errors/404')
    expect(document.title).toBe('배포 승인 | GSCode 배포 포털')
    await testRouter.push('/untitled')
    expect(document.title).toBe('GSCode 배포 포털')
  })
})
