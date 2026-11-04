<script setup lang="ts">
// 이 저장소 추가: 영역 안에서 불러오는 중임을 보이는 회전 아이콘. 전역 로딩($loading)과 같은 모양입니다.
// 화면 읽기 프로그램에는 label을 알리고, 움직임 줄이기 설정이면 styles/base.css가 회전을 멈춥니다.
import XIcon from './XIcon.vue'

withDefaults(
  defineProps<{
    size?: 'sm' | 'md' | 'lg' | 'xl'
    /** 화면 읽기 프로그램에 알릴 문구 */
    label?: string
  }>(),
  { size: 'lg', label: '불러오는 중' },
)
</script>

<template>
  <span class="x-spinner" role="status">
    <XIcon icon="loading-02" :size="size" />
    <span class="sr-only">{{ label }}</span>
  </span>
</template>

<style>
.x-spinner {
  display: inline-flex;
  color: var(--x-color-fg-primary);
}
</style>
