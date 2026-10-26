<script lang="ts">
import type { AppStage, AppStatus } from '@/api/project'

/** 대시보드 밖(앱 상세 등)에서 앱 상태만 알 때 쓰는 진행 단계. 승인 대기는 공개 요청을 봐야 알 수 있어 여기서는 나오지 않습니다. */
export function stageOfStatus(status: AppStatus): AppStage {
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
