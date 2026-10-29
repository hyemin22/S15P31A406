<script lang="ts">
/**
 * 디자인의 상태 배지 다섯 가지.
 * success: 완료·정상, info: 진행·확인 중, warning: 승인 대기·주의, danger: 실패·장애, neutral: 중지·보관
 */
export type StatusTone = 'success' | 'info' | 'warning' | 'danger' | 'neutral'
</script>

<script setup lang="ts">
import { computed } from 'vue'
import type { XBadgeColor } from '@/components/x'

const props = defineProps<{
  tone: StatusTone
}>()

// 상태 의미를 x-badge 색으로 옮깁니다. 실패·장애(danger)는 error입니다.
const TONE_COLOR: Record<StatusTone, XBadgeColor> = {
  success: 'success',
  info: 'info',
  warning: 'warning',
  danger: 'error',
  neutral: 'neutral',
}

const color = computed(() => TONE_COLOR[props.tone])
</script>

<template>
  <x-status-badge :color="color"><slot /></x-status-badge>
</template>
