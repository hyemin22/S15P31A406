<script setup lang="ts">
import { computed } from 'vue'
import type { ApprovalStatus } from '@/api/approval'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  status: ApprovalStatus
}>()

// 보완 요청은 다시 요청할 수 있어 주의, 반려(없앤 판정, 지난 기록만)는 요청이 끝났으므로 실패 색을 씁니다.
const BADGES: Record<ApprovalStatus, { tone: StatusTone; label: string }> = {
  PENDING: { tone: 'warning', label: '승인 대기' },
  APPROVED: { tone: 'success', label: '승인' },
  CHANGE_REQUIRED: { tone: 'warning', label: '보완 요청' },
  REJECTED: { tone: 'danger', label: '반려' },
  CANCELED: { tone: 'neutral', label: '취소' },
}

const badge = computed(() => BADGES[props.status])
</script>

<template>
  <StatusBadge :tone="badge.tone">{{ badge.label }}</StatusBadge>
</template>
