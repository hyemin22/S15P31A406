<script lang="ts">
import type { AppStage, AppStatus } from '@/api/project'

/**
 * 대시보드 밖(앱 상세 등)에서 앱 상태로 정하는 진행 단계. 대시보드(PROJ-08)와 같은 기준으로, 승인 대기 중인 공개 요청이
 * 있으면([pendingReview]) 승인 대기이고 중지 · 보관된 앱은 요청이 남아 있어도 중지입니다.
 */
export function stageOfStatus(status: AppStatus, pendingReview = false): AppStage {
  if (status === 'STOPPED' || status === 'ARCHIVED') return 'STOPPED'
  if (pendingReview) return 'PENDING_REVIEW'
  if (status === 'OPERATING') return 'OPERATING'
  if (status === 'DEVELOPING') return 'DEVELOPING'
  return 'STOPPED'
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  stage: AppStage
  /** 개발 환경에 배포된 이미지가 있으면 「만드는 중」 대신 「확인용 배포 완료」로 보여 줍니다. */
  devDeployed?: boolean
}>()

// 화면 기획의 앱 상태 배지: 만드는 중 · 확인용 배포 완료 · 승인 대기 · 운영 중 · 중지
const badge = computed<{ tone: StatusTone; label: string }>(() => {
  switch (props.stage) {
    case 'PENDING_REVIEW':
      return { tone: 'warning', label: '승인 대기' }
    case 'OPERATING':
      return { tone: 'success', label: '운영 중' }
    case 'STOPPED':
      return { tone: 'neutral', label: '중지' }
    default:
      return { tone: 'info', label: props.devDeployed ? '확인용 배포 완료' : '만드는 중' }
  }
})
</script>

<template>
  <StatusBadge :tone="badge.tone">{{ badge.label }}</StatusBadge>
</template>
