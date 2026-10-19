<script lang="ts">
/**
 * 디자인의 상태 배지 다섯 가지.
 * success: 완료·정상, info: 진행·확인 중, warning: 승인 대기·주의, danger: 실패·장애, neutral: 중지·보관
 */
export type StatusTone = 'success' | 'info' | 'warning' | 'danger' | 'neutral'
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { cn } from '@/lib/utils'
import { Badge } from '@/components/ui/badge'

const props = defineProps<{
  tone: StatusTone
}>()

const TONE_CLASS: Record<StatusTone, string> = {
  success: 'bg-success-soft text-success-soft-foreground',
  info: 'bg-info-soft text-info-soft-foreground',
  warning: 'bg-warning-soft text-warning-soft-foreground',
  danger: 'bg-danger-soft text-danger-soft-foreground',
  neutral: 'bg-muted text-muted-foreground',
}

const toneClass = computed(() => TONE_CLASS[props.tone])
</script>

<template>
  <Badge
    :class="
      cn(
        'h-[26px] gap-1.5 rounded-md border-0 pr-2.5 pl-2 text-[13px] leading-5 font-medium',
        toneClass,
      )
    "
  >
    <span class="size-1.5 shrink-0 rounded-full bg-current" aria-hidden="true" />
    <slot />
  </Badge>
</template>
