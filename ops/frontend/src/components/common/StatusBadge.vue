<script lang="ts">
/**
 * 상태 배지 다섯 가지.
 * success: 완료·정상, info: 진행·확인 중, warning: 승인 대기·주의, danger: 실패·장애, neutral: 중지·보관
 */
export type StatusTone = 'success' | 'info' | 'warning' | 'danger' | 'neutral'
</script>

<script setup lang="ts">
import type { XBadgeColor } from '@/components/x'

// 화면이 쓰던 tone 이름을 x-status-badge 색으로 바꿉니다. 표·제목 줄 어디서나 작은 배지로 씁니다.
defineProps<{
  tone: StatusTone
}>()

const TONE_COLOR: Record<StatusTone, XBadgeColor> = {
  success: 'success',
  info: 'info',
  warning: 'warning',
  danger: 'error',
  neutral: 'neutral',
}
</script>

<template>
  <x-status-badge :color="TONE_COLOR[tone]" size="small"><slot /></x-status-badge>
</template>
