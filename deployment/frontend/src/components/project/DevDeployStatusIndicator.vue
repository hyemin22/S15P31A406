<script lang="ts">
import type { DevDeployStatus } from '@/api/deployment'

/** 최근 확인용 배포 상태의 짧은 이름. 대시보드 목록에 씁니다. */
export const DEV_DEPLOY_STATUS_LABELS: Record<DevDeployStatus, string> = {
  BUILDING: '빌드 중',
  DEPLOYING: '반영 중',
  SUCCEEDED: '배포 성공',
  FAILED: '배포 실패',
  CANCELED: '배포 취소됨',
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { CircleCheckIcon, CircleXIcon, LoaderCircleIcon, TriangleAlertIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'

/**
 * 최근 확인용 배포 상태를 아이콘과 짧은 글로 보여 줍니다. 빌드 중 · 반영 중은 돌아가는 아이콘이고,
 * 취소됨은 앱 상세 진행 단계와 같이 주의 색 경고 아이콘입니다.
 */
const props = defineProps<{
  status: DevDeployStatus
}>()

const TONE: Record<DevDeployStatus, string> = {
  BUILDING: 'text-primary',
  DEPLOYING: 'text-primary',
  SUCCEEDED: 'text-success-soft-foreground',
  FAILED: 'text-danger',
  CANCELED: 'text-warning-soft-foreground',
}

const running = computed(() => props.status === 'BUILDING' || props.status === 'DEPLOYING')
</script>

<template>
  <span
    role="status"
    :data-status="status"
    :class="cn('inline-flex items-center gap-1 text-caption font-medium', TONE[status])"
  >
    <span class="sr-only">확인용 배포: </span>
    <LoaderCircleIcon v-if="running" class="size-3.5 animate-spin" aria-hidden="true" />
    <CircleCheckIcon v-else-if="status === 'SUCCEEDED'" class="size-3.5" aria-hidden="true" />
    <CircleXIcon v-else-if="status === 'FAILED'" class="size-3.5" aria-hidden="true" />
    <TriangleAlertIcon v-else class="size-3.5" aria-hidden="true" />
    {{ DEV_DEPLOY_STATUS_LABELS[status] }}
  </span>
</template>
