import type { Router } from 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 브라우저 탭에 보일 화면 이름입니다. "<화면 이름> | GSCode 운영 관리"로 붙습니다. */
    title?: string
  }
}

export const SITE_TITLE = 'GSCode 운영 관리'

export function pageTitle(title?: string) {
  return title ? `${title} | ${SITE_TITLE}` : SITE_TITLE
}

/** 이동을 마친 화면의 제목으로 탭 제목을 바꿉니다. 막히거나 취소된 이동은 지금 화면의 제목을 둡니다. */
export function trackPageTitle(router: Router) {
  router.afterEach((to, _from, failure) => {
    if (failure) return
    document.title = pageTitle(to.meta.title)
  })
}
