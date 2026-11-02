import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import ServiceListView from '@/views/ServiceListView.vue'
import { checkAccess, FORBIDDEN_ROUTE } from '@/auth/guard'
import { getSession } from '@/auth/session'
import { trackPageTitle } from './title'

// 첫 화면인 운영 현황만 처음 JS에 싣고, 나머지 화면은 들어갈 때 따로 받아 첫 로딩을 줄입니다.
const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      component: AppLayout,
      children: [
        { path: '', redirect: { name: 'service-list' } },
        // OPS-01 운영 현황
        {
          path: 'services',
          name: 'service-list',
          component: ServiceListView,
          meta: { title: '운영 현황' },
        },
        // 예전 비활성 서비스 화면(OPS-03)은 운영 현황에 합쳤습니다(S15P31A406-364). 북마크는 중단 목록으로 보냅니다.
        {
          path: 'services/inactive',
          redirect: { name: 'service-list', query: { stage: 'STOPPED' } },
        },
        // OPS-02 서비스 상세. 숫자만 받아서 'inactive' 같은 경로와 겹치지 않습니다.
        {
          path: 'services/:projectId(\\d+)',
          name: 'service-detail',
          component: () => import('@/views/ServiceDetailView.vue'),
          meta: { title: '서비스 상세' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // 내 알림과 알림 채널 확인(NOTI-01~04). 헤더의 알림 버튼으로 들어옵니다.
        {
          path: 'notifications',
          name: 'notifications',
          component: () => import('@/views/NotificationView.vue'),
          meta: { title: '알림' },
        },
        // ADM-05 앱 관리(배포 포털에서 옮김, S15P31A406-306). PROJ-11은 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'apps',
          name: 'app-management',
          component: () => import('@/views/AppManagementView.vue'),
          meta: { title: '앱 관리' },
        },
        // USER-02·03 사용자 · 역할(배포 포털에서 옮김, S15P31A406-267). API는 인증 서버에 있습니다.
        {
          path: 'users',
          name: 'user-management',
          component: () => import('@/views/UserManagementView.vue'),
          meta: { title: '사용자 · 역할' },
        },
        // ADM-04 데이터 소스(배포 포털에서 옮김, S15P31A406-306). DS-01~04는 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'data-sources',
          name: 'data-sources',
          component: () => import('@/views/DataSourceView.vue'),
          meta: { title: '데이터 소스' },
        },
        // ADM-06 템플릿 관리(S15P31A406-358). TMPL-04 · 05는 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'templates',
          name: 'templates',
          component: () => import('@/views/TemplateManagementView.vue'),
          meta: { title: '템플릿 관리' },
        },
        // OPS-14~19 개발 규칙(get_rules가 돌려주는 규칙 묶음) 관리
        {
          path: 'rules',
          name: 'rules',
          component: () => import('@/views/RuleManagementView.vue'),
          meta: { title: '개발 규칙' },
        },
      ],
    },
    // 관리자가 아닌 회원의 안내 화면. 운영 관리 레이아웃 밖에 두어 메뉴·데이터를 부르지 않습니다.
    {
      path: '/forbidden',
      name: FORBIDDEN_ROUTE,
      component: () => import('@/views/ForbiddenView.vue'),
      meta: { title: '권한 없음' },
    },
  ],
})

router.beforeEach((to) => checkAccess(getSession(), to))
trackPageTitle(router)
export default router
