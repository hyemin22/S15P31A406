<script setup lang="ts">
import { computed } from 'vue'
import type { InactiveService } from '@/api/lifecycle'
import { formatMonthDay } from '@/lib/format'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  service: InactiveService
}>()

// 알림 후 3일 동안 응답이 없으면 관리자에게도 알리므로 장애 색으로 올립니다.
const ADMIN_NOTICE_DAYS = 3

const badge = computed<{ tone: StatusTone; label: string }>(() => {
  const { stage, noResponseDays, stageChangedAt } = props.service
  switch (stage) {
    case 'DETECTED':
      return { tone: 'neutral', label: `${formatMonthDay(stageChangedAt)} 감지` }
    case 'NOTIFIED':
      if (noResponseDays !== null && noResponseDays >= ADMIN_NOTICE_DAYS) {
        return { tone: 'danger', label: `무응답 ${noResponseDays}일 · 관리자 알림` }
      }
      return { tone: 'warning', label: `알림 ${noResponseDays ?? 0}일` }
    case 'STOPPED':
      return { tone: 'neutral', label: '중지' }
    case 'ARCHIVED':
      return { tone: 'neutral', label: '보관' }
    case 'DISPOSED':
      return { tone: 'neutral', label: '폐기' }
  }
  return { tone: 'neutral', label: stage }
})
</script>

<template>
  <StatusBadge :tone="badge.tone">{{ badge.label }}</StatusBadge>
</template>
