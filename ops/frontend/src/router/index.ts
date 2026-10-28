import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import ServiceListView from '@/views/ServiceListView.vue'
import ServiceDetailView from '@/views/ServiceDetailView.vue'
import InactiveServiceView from '@/views/InactiveServiceView.vue'
import NotificationView from '@/views/NotificationView.vue'
import ForbiddenView from '@/views/ForbiddenView.vue'
import RuleManagementView from '@/views/RuleManagementView.vue'
import UserManagementView from '@/views/UserManagementView.vue'
import AppManagementView from '@/views/AppManagementView.vue'
import DataSourceView from '@/views/DataSourceView.vue'
import TemplateManagementView from '@/views/TemplateManagementView.vue'
import { checkAccess, FORBIDDEN_ROUTE } from '@/auth/guard'
import { getSession } from '@/auth/session'
import { trackPageTitle } from './title'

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
        // OPS-03 비활성 서비스
        {
          path: 'services/inactive',
          name: 'inactive-services',
          component: InactiveServiceView,
          meta: { title: '비활성 서비스' },
        },
        // OPS-02 서비스 상세. 숫자만 받아서 'inactive' 같은 경로와 겹치지 않습니다.
        {
          path: 'services/:projectId(\\d+)',
          name: 'service-detail',
          component: ServiceDetailView,
          meta: { title: '서비스 상세' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // 내 알림과 알림 채널 확인(NOTI-01~04). 헤더의 알림 버튼으로 들어옵니다.
        {
          path: 'notifications',
          name: 'notifications',
          component: NotificationView,
          meta: { title: '알림' },
        },
        // ADM-05 앱 관리(배포 포털에서 옮김, S15P31A406-306). PROJ-11은 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'apps',
          name: 'app-management',
          component: AppManagementView,
          meta: { title: '앱 관리' },
        },
        // USER-02·03 사용자 · 역할(배포 포털에서 옮김, S15P31A406-267). API는 인증 서버에 있습니다.
        {
          path: 'users',
          name: 'user-management',
          component: UserManagementView,
          meta: { title: '사용자 · 역할' },
        },
        // ADM-04 데이터 소스(배포 포털에서 옮김, S15P31A406-306). DS-01~04는 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'data-sources',
          name: 'data-sources',
          component: DataSourceView,
          meta: { title: '데이터 소스' },
        },
        // ADM-06 템플릿 관리(S15P31A406-358). TMPL-04 · 05는 Gateway가 배포 플랫폼 백엔드로 보냅니다.
        {
          path: 'templates',
          name: 'templates',
          component: TemplateManagementView,
          meta: { title: '템플릿 관리' },
        },
        // OPS-14~19 개발 규칙(get_rules가 돌려주는 규칙 묶음) 관리
        {
          path: 'rules',
          name: 'rules',
          component: RuleManagementView,
          meta: { title: '개발 규칙' },
        },
      ],
    },
    // 관리자가 아닌 회원의 안내 화면. 운영 관리 레이아웃 밖에 두어 메뉴·데이터를 부르지 않습니다.
    {
      path: '/forbidden',
      name: FORBIDDEN_ROUTE,
      component: ForbiddenView,
      meta: { title: '권한 없음' },
    },
  ],
})

router.beforeEach((to) => checkAccess(getSession(), to))
trackPageTitle(router)
export default router
