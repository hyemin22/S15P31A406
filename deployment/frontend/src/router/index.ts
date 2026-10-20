import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import ApprovalListView from '@/views/ApprovalListView.vue'
import ApprovalReviewView from '@/views/ApprovalReviewView.vue'
import PublishRequestStatusView from '@/views/PublishRequestStatusView.vue'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      component: AppLayout,
      children: [
        // 대시보드를 만들기 전까지는 배포 승인을 첫 화면으로 둡니다.
        { path: '', redirect: { name: 'approval-list' } },
        // APV-01 배포 승인
        { path: 'approvals', name: 'approval-list', component: ApprovalListView },
        // APV-02 승인 검토. 숫자만 받습니다.
        {
          path: 'approvals/:publishRequestId(\\d+)',
          name: 'approval-review',
          component: ApprovalReviewView,
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
        // DEP-04 요청 현황(공개 배포 요청). 공개 요청(DEP-03) 화면이 요청한 뒤 이 주소로 보냅니다.
        {
          path: 'publish-requests/:publishRequestId(\\d+)',
          name: 'publish-request-status',
          component: PublishRequestStatusView,
          props: (route) => ({ publishRequestId: Number(route.params.publishRequestId) }),
        },
      ],
    },
  ],
})

export default router
