import type { InjectionKey } from 'vue'

/**
 * 앱 상세가 레이아웃에 보는 사람이 그 앱의 제작자인지 알려 줍니다.
 * 제작자면 대시보드, 아니면 앱 스토어 메뉴를 현재 위치로 표시합니다. 프로젝트를 받기 전에는 null입니다.
 */
export const APP_OWNER_VIEW_KEY: InjectionKey<(owner: boolean | null) => void> =
  Symbol('app-owner-view')
