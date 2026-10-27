import type { InjectionKey } from 'vue'

/**
 * 앱 상세를 보는 사람의 자리. 제작자(owner)면 대시보드, 앱 관리 목록에서 들어온 관리자(admin)면 앱 관리,
 * 나머지(visitor)는 앱 스토어 메뉴를 현재 위치로 표시합니다.
 */
export type AppDetailViewer = 'owner' | 'visitor' | 'admin'

/** 앱 상세가 레이아웃에 보는 사람의 자리를 알려 줍니다. 프로젝트를 받기 전에는 null입니다. */
export const APP_OWNER_VIEW_KEY: InjectionKey<(viewer: AppDetailViewer | null) => void> =
  Symbol('app-owner-view')

/** 앱 관리(ADM-05) 목록이 앱 상세로 보낼 때 history state의 from에 싣는 값. 주소는 그대로 두고 새로고침해도 남습니다. */
export const FROM_ADMIN_APPS = 'admin-apps'
