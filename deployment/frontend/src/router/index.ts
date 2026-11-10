import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import AuthView from '@/views/AuthView.vue'
import ApprovalListView from '@/views/ApprovalListView.vue'
import ApprovalReviewView from '@/views/ApprovalReviewView.vue'
import AppDetailView from '@/views/AppDetailView.vue'
import AppViewerView from '@/views/AppViewerView.vue'
import AppStoreView from '@/views/AppStoreView.vue'
import DashboardView from '@/views/DashboardView.vue'
import DevDeployView from '@/views/DevDeployView.vue'
import ProjectRepositoryView from '@/views/ProjectRepositoryView.vue'
import ProjectTransferView from '@/views/ProjectTransferView.vue'
import PublishRequestStatusView from '@/views/PublishRequestStatusView.vue'
import PublishRequestView from '@/views/PublishRequestView.vue'
import AccessDeniedView from '@/views/AccessDeniedView.vue'
import AccountView from '@/views/AccountView.vue'
import AiConnectionsView from '@/views/AiConnectionsView.vue'
import OAuthConsentView from '@/views/OAuthConsentView.vue'
import ErrorView from '@/views/ErrorView.vue'
import NotificationView from '@/views/NotificationView.vue'
import InquiryListView from '@/views/InquiryListView.vue'
import InquiryNewView from '@/views/InquiryNewView.vue'
import InquiryDetailView from '@/views/InquiryDetailView.vue'
import GuideHomeView from '@/views/GuideHomeView.vue'
import GuideArticleView from '@/views/GuideArticleView.vue'
import { getSession } from '@/auth/runtime'
import { checkAccess } from '@/auth/guard'
import { trackPageTitle } from './title'
import { moveToOps } from './movedToOps'
import { openLeavingEmbedInNewTab } from './embed'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/errors/:status(\\d{3})',
      name: 'error',
      component: ErrorView,
      props: (route) => ({ status: Number(route.params.status) }),
      meta: { requiresAuth: true, errorPage: true },
    },
    { path: '/login', name: 'auth', component: AuthView, meta: { title: '로그인' } },
    {
      path: '/auth/callback',
      name: 'auth-callback',
      component: AuthView,
      meta: { title: '로그인' },
    },
    // AI 도구 연결 동의(ADR 0020). 인증 서버가 인가 요청을 확인한 뒤 보냅니다. 메뉴 없이 한 장으로 보여 줍니다.
    {
      path: '/oauth/consent',
      name: 'oauth-consent',
      component: OAuthConsentView,
      meta: { requiresAuth: true, title: 'AI 도구 연결 동의' },
    },
    // 사용자 · 역할(S15P31A406-267), 앱 관리 · 데이터 소스(S15P31A406-306)는 운영 관리로 옮겼습니다. 예전 주소는 운영 관리의
    // 같은 화면으로 보내고, 운영 관리 주소(VITE_OPS_URL)가 없으면 없는 화면(404)을 보여 줍니다.
    ...(
      [
        ['/admin/users', 'user-management-moved', '/users'],
        ['/admin/apps', 'admin-apps-moved', '/services'],
        ['/admin/data-sources', 'data-source-admin-moved', '/data-sources'],
      ] as const
    ).map(([path, name, opsPath]) => ({
      path,
      name,
      component: ErrorView,
      props: { status: 404 },
      meta: { requiresAuth: true, errorPage: true },
      beforeEnter: () => moveToOps(opsPath),
    })),
    // 운영 관리 서비스 상세의 「앱 상세」 탭(S15P31A406-497). 메뉴 · 헤더 없이 앱 상세만 그려 운영 관리가 iframe으로 엽니다.
    {
      path: '/embed/apps/:projectId(\\d+)',
      name: 'app-detail-embed',
      component: AppDetailView,
      meta: { requiresAuth: true, title: '앱 상세', embed: true },
      props: (route) => ({ projectId: Number(route.params.projectId) }),
    },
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
        // 내 정보. 헤더를 둔 채 보여 주어 포털 전환 · 메뉴로 돌아갈 수 있게 합니다(S15P31A406-388).
        // 헤더의 내 정보는 사용자 정보 창으로 열고, 이 주소는 같은 내용을 화면으로 보여 줍니다(S15P31A406-417).
        {
          path: 'account',
          name: 'account',
          component: AccountView,
          meta: { title: '내 정보' },
        },
        // HOME 앱 만들기(메뉴 이름만 바꾸고 주소 · 라우트 이름은 dashboard로 둡니다, S15P31A406-363). 내가 담당한 앱과 다음 할 일
        {
          path: 'dashboard',
          name: 'dashboard',
          component: DashboardView,
          meta: { title: '앱 만들기' },
        },
        // STORE-01 앱 스토어. 운영 중인 앱만 보여 줍니다.
        { path: 'apps', name: 'app-store', component: AppStoreView, meta: { title: '앱 스토어' } },
        {
          path: 'apps/:projectId(\\d+)/view',
          name: 'app-viewer',
          component: AppViewerView,
          meta: { title: '앱 보기', appViewer: true },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // STORE-02 앱 상세
        {
          path: 'apps/:projectId(\\d+)',
          name: 'app-detail',
          component: AppDetailView,
          meta: { title: '앱 상세' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // PRJ-02 새 앱 만들기는 포털에 두지 않고 Codex · Claude Code의 기획 스킬(MCP create_project)로 합니다.
        // PRJ-02b 저장소와 개발 시작 안내. 저장소 없이 등록된 예전 프로젝트는 여기서 저장소를 만듭니다.
        {
          path: 'projects/:projectId(\\d+)/repository',
          name: 'project-repository',
          component: ProjectRepositoryView,
          meta: { title: '저장소와 개발 시작' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // APV-01 배포 승인
        {
          path: 'approvals',
          name: 'approval-list',
          component: ApprovalListView,
          meta: { reviewOnly: true, title: '배포 승인' },
        },
        // APV-02 승인 검토. 숫자만 받습니다.
        {
          path: 'approvals/:publishRequestId(\\d+)',
          name: 'approval-review',
          component: ApprovalReviewView,
          meta: { reviewOnly: true, title: '승인 검토' },
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
        // PROJ-10 프로젝트 이관. 저장소만 두고 새 이름·서비스 주소·배포 방식의 프로젝트로 옮깁니다.
        {
          path: 'projects/:projectId(\\d+)/transfer',
          name: 'project-transfer',
          component: ProjectTransferView,
          meta: { title: '프로젝트 이관' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // DEP-01 확인용 배포(개발 배포 요청). 앱 만들기와 앱 상세에서 앱마다 들어옵니다.
        {
          path: 'projects/:projectId(\\d+)/dev-deploy',
          name: 'dev-deploy',
          component: DevDeployView,
          meta: { title: '확인용 배포' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // DEP-03 공개 요청(공개 배포 요청)
        {
          path: 'projects/:projectId(\\d+)/publish',
          name: 'publish-request',
          component: PublishRequestView,
          meta: { title: '공개 요청' },
          props: (route) => ({ projectId: Number(route.params.projectId) }),
        },
        // DEP-04 요청 현황(공개 배포 요청). 공개 요청(DEP-03) 화면이 요청한 뒤 이 주소로 보냅니다.
        {
          path: 'publish-requests/:publishRequestId(\\d+)',
          name: 'publish-request-status',
          component: PublishRequestStatusView,
          meta: { title: '요청 현황' },
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
        // SET-01 내 설정 > AI 도구 연결(ADR 0020)
        {
          path: 'settings/ai-connections',
          name: 'ai-connections',
          component: AiConnectionsView,
          meta: { title: 'AI 도구 연결' },
        },
        // 내 알림(NOTI-01~03). 헤더의 알림 버튼으로 들어옵니다. 알림은 운영 관리 백엔드가 가집니다.
        {
          path: 'notifications',
          name: 'notifications',
          component: NotificationView,
          meta: { title: '알림' },
        },
        // INQ-01~03 문의 게시판(S15P31A406-434). 로그인한 사용자는 모두 봅니다(보안 사고 문의는 작성자 · 관리자만).
        // 문의 알림의 링크(/inquiries/{번호})도 이 화면으로 옵니다.
        {
          path: 'inquiries',
          name: 'inquiry-list',
          component: InquiryListView,
          meta: { title: '문의' },
        },
        {
          path: 'inquiries/new',
          name: 'inquiry-new',
          component: InquiryNewView,
          meta: { title: '문의 쓰기' },
        },
        {
          path: 'inquiries/:inquiryId(\\d+)',
          name: 'inquiry-detail',
          component: InquiryDetailView,
          meta: { title: '문의 상세' },
          props: (route) => ({ inquiryId: Number(route.params.inquiryId) }),
        },
        // 작성자의 글 고치기(S15P31A406-490). 쓰기 화면을 고치기 모드로 씁니다.
        {
          path: 'inquiries/:inquiryId(\\d+)/edit',
          name: 'inquiry-edit',
          component: InquiryNewView,
          meta: { title: '문의 고치기' },
          props: (route) => ({ inquiryId: Number(route.params.inquiryId) }),
        },
        // GUIDE-01 가이드(S15P31A406-39). 사용 매뉴얼을 할 일 단위로 나눈 가이드입니다. 로그인한 사용자는 모두 봅니다.
        { path: 'guide', name: 'guide', component: GuideHomeView, meta: { title: '가이드' } },
        {
          path: 'guide/:slug([a-z0-9-]+)',
          name: 'guide-article',
          component: GuideArticleView,
          meta: { title: '가이드' },
          props: (route) => ({ slug: String(route.params.slug) }),
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: ErrorView,
      props: { status: 404 },
      meta: { requiresAuth: true, errorPage: true },
    },
  ],
})

openLeavingEmbedInNewTab(router)
router.beforeEach((to) => checkAccess(getSession(), to))
trackPageTitle(router)
export default router
