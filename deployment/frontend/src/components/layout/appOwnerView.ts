import type { InjectionKey } from 'vue'

/**
 * 앱 상세를 보는 사람의 자리. 제작자(owner)면 앱 만들기, 나머지(visitor)는 앱 스토어 메뉴를 현재 위치로 표시합니다.
 * 관리자도 제작자가 아니면 앱 스토어입니다. 앱 관리는 운영 관리로 옮겼습니다(S15P31A406-306).
 */
export type AppDetailViewer = 'owner' | 'visitor'

/** 앱 상세가 레이아웃에 보는 사람의 자리를 알려 줍니다. 프로젝트를 받기 전에는 null입니다. */
export const APP_OWNER_VIEW_KEY: InjectionKey<(viewer: AppDetailViewer | null) => void> =
  Symbol('app-owner-view')
