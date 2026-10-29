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

/**
 * 최근 확인용 배포 상태를 아이콘과 짧은 글로 보여 줍니다. 빌드 중 · 반영 중은 돌아가는 아이콘이고,
 * 취소됨은 앱 상세 진행 단계와 같이 주의 색 경고 아이콘입니다.
 */
const props = defineProps<{
  status: DevDeployStatus
}>()

/** 진행 중은 primary, 성공 success, 실패 error, 취소 warning 글자색입니다. */
const TONE: Record<DevDeployStatus, string> = {
  BUILDING: 'x-fc--primary',
  DEPLOYING: 'x-fc--primary',
  SUCCEEDED: 'x-fc--success',
  FAILED: 'x-fc--error',
  CANCELED: 'x-fc--warning',
}

const ICON: Record<DevDeployStatus, string> = {
  BUILDING: 'loading-01',
  DEPLOYING: 'loading-01',
  SUCCEEDED: 'check-circle',
  FAILED: 'x-circle',
  CANCELED: 'alert-triangle',
}

const tone = computed(() => TONE[props.status])
</script>

<template>
  <span
    role="status"
    :data-status="status"
    class="dev-deploy-status hp-fs--sm hp-fw--medium"
    :class="tone"
  >
    <span class="sr-only">확인용 배포: </span>
    <x-icon :icon="ICON[status]" size="sm" />
    {{ DEV_DEPLOY_STATUS_LABELS[status] }}
  </span>
</template>

<style scoped>
.dev-deploy-status {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
</style>
