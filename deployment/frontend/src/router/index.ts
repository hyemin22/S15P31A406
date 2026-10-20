import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import ApprovalListView from '@/views/ApprovalListView.vue'
import ApprovalReviewView from '@/views/ApprovalReviewView.vue'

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
      ],
    },
  ],
})

export default router
