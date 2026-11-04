import type { Router } from 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 브라우저 탭에 보일 화면 이름입니다. "<화면 이름> | GSCode 배포 포털"로 붙습니다. */
    title?: string
    /** 오류 화면(ErrorView)입니다. 탭 제목은 오류 화면이 직접 정합니다. */
    errorPage?: boolean
    /** 배포된 앱을 헤더·사이드바 안에서 표시하는 화면입니다. */
    appViewer?: boolean
    /** 운영 관리가 iframe으로 여는 화면입니다(router/embed.ts). 다른 화면으로 가는 링크는 새 탭으로 엽니다. */
    embed?: boolean
  }
}

export const SITE_TITLE = 'GSCode 배포 포털'

export function pageTitle(title?: string) {
  return title ? `${title} | ${SITE_TITLE}` : SITE_TITLE
}

/**
 * 이동을 마친 화면의 제목으로 탭 제목을 바꿉니다. 막히거나 취소된 이동은 지금 화면의 제목을 둡니다.
 * 오류 화면(ErrorView)은 "404 · 페이지를 찾을 수 없어요 | GSCode"처럼 오류 화면 규칙으로 직접 정합니다.
 */
export function trackPageTitle(router: Router) {
  router.afterEach((to, _from, failure) => {
    if (failure || to.meta.errorPage) return
    document.title = pageTitle(to.meta.title)
  })
}
