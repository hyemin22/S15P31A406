import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import AuthView from '@/views/AuthView.vue'
import ApprovalListView from '@/views/ApprovalListView.vue'
import ApprovalReviewView from '@/views/ApprovalReviewView.vue'
import DataSourceAdminView from '@/views/DataSourceAdminView.vue'
import DevDeployView from '@/views/DevDeployView.vue'
import PublishRequestStatusView from '@/views/PublishRequestStatusView.vue'
import PublishRequestView from '@/views/PublishRequestView.vue'
import UserManagementView from '@/views/UserManagementView.vue'
import AccessDeniedView from '@/views/AccessDeniedView.vue'
import ErrorView from '@/views/ErrorView.vue'
import { getSession } from '@/auth/runtime'
import { checkAccess } from '@/auth/guard'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/errors/:status(\\d{3})',
      name: 'error',
      component: ErrorView,
      props: (route) => ({ status: Number(route.params.status) }),
      meta: { publicError: true },
    },
    { path: '/login', name: 'auth', component: AuthView },
    { path: '/auth/callback', name: 'auth-callback', component: AuthView },
    { path: '/account', name: 'account', component: AuthView, meta: { requiresAuth: true } },
    {
      path: '/forbidden',
      name: 'forbidden',
      component: AccessDeniedView,
      meta: { requiresAuth: true },
    },
    {
      path: '/',
      component: AppLayout,
      meta: { requiresAuth: true },
      children: [
        { path: '', redirect: { name: 'auth' } },
        {
          path: 'admin/users',
          name: 'user-management',
          component: UserManagementView,
          meta: { adminOnly: true },
        },
        // APV-01 배포 승인
        {
          path: 'approvals',
          name: 'approval-list',
          component: ApprovalListView,
          meta: { reviewOnly: true },
        },
        // APV-02 승인 검토. 숫자만 받습니다.
        {
          path: 'approvals/:publishRequestId(\\d+)',
          name: 'approval-review',
          component: ApprovalReviewView,
          meta: { reviewOnly: true },
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
        // DEP-01 확인용 배포(개발 배포 요청). 앱 목록이 아직 없어 앱마다 주소를 둡니다.
        {
          path: 'projects/:projectId(\\d+)/dev-deploy',
          name: 'dev-deploy',
          component: DevDeployView,
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // DEP-03 공개 요청(공개 배포 요청)
        {
          path: 'projects/:projectId(\\d+)/publish',
          name: 'publish-request',
          component: PublishRequestView,
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // DEP-04 요청 현황(공개 배포 요청). 공개 요청(DEP-03) 화면이 요청한 뒤 이 주소로 보냅니다.
        {
          path: 'publish-requests/:publishRequestId(\\d+)',
          name: 'publish-request-status',
          component: PublishRequestStatusView,
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
        // ADM-04 데이터 소스(관리자). 관리자가 아니면 등록·수정·삭제 API가 403을 돌려줍니다.
        {
          path: 'admin/data-sources',
          name: 'data-source-admin',
          component: DataSourceAdminView,
          meta: { adminOnly: true },
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: ErrorView,
      props: { status: 404 },
      meta: { publicError: true },
    },
  ],
})

router.beforeEach((to) => checkAccess(getSession(), to))
export default router
