import type { RouteLocationRaw } from 'vue-router'
import type { GuideLink } from './guides'

/** 가이드 문서 주소. anchor를 주면 그 구역(#step-2 등)으로 갑니다. */
export function guideRoute(slug: string, anchor?: string): RouteLocationRaw {
  return { name: 'guide-article', params: { slug }, hash: anchor ? `#${anchor}` : undefined }
}

/** 가이드 데이터의 링크를 라우터 주소로 바꿉니다. slug가 없으면 지금 가이드의 구역 링크입니다. */
export function guideLinkRoute(link: GuideLink, currentSlug: string): RouteLocationRaw {
  return guideRoute(link.slug ?? currentSlug, link.anchor)
}
