import type { Breadcrumb } from '@/components/common/PageHeader.vue'

/**
 * 앱 하위 화면(저장소와 개발 시작 · 확인용 배포 · 공개 요청 · 요청 현황 · 이관)의 위치 표시.
 * 왼쪽 메뉴가 이 화면들을 앱 만들기로 강조하므로 앱 만들기에서 시작하고, 앱을 받은 뒤 앱 이름(앱 상세)을 잇습니다.
 * 앱을 못 받은 화면은 앱 만들기만 잇습니다.
 */
export function appSubpageBreadcrumbs(
  app: { projectId: number; name: string } | null,
): Breadcrumb[] {
  return [
    { label: '앱 만들기', to: { name: 'dashboard' } },
    ...(app
      ? [{ label: app.name, to: { name: 'app-detail', params: { projectId: app.projectId } } }]
      : []),
  ]
}
