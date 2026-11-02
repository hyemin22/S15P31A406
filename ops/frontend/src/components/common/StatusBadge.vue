<script lang="ts">
/**
 * 상태 배지. GSC X 배지 색 중 화면에서 쓰는 것에 뜻을 붙입니다.
 * success: 완료·정상, info: 진행 중, warning: 주의, challenge: 심사·승인 대기·확인 필요, danger: 실패·장애,
 * primary: 강조(안 읽음), neutral: 기본, disabled: 중단·해당 없음·비활성·읽음
 */
export type StatusTone =
  'success' | 'info' | 'warning' | 'challenge' | 'danger' | 'primary' | 'neutral' | 'disabled'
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
  challenge: 'challenge',
  danger: 'error',
  primary: 'primary',
  neutral: 'neutral',
  disabled: 'disabled',
}
</script>

<template>
  <x-status-badge :color="TONE_COLOR[tone]" size="small"><slot /></x-status-badge>
</template>
