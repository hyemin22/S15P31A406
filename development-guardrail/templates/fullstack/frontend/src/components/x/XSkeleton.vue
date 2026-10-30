<script setup lang="ts">
// 이 저장소 추가: 불러오는 동안 자리를 잡아 두는 회색 막대. 화면 읽기 프로그램에는 숨깁니다.
withDefaults(
  defineProps<{
    /** CSS 길이 */
    width?: string
    height?: string
    /** rect: 사각, circle: 원, text: 글자 줄 */
    shape?: 'rect' | 'circle' | 'text'
  }>(),
  { width: '100%', height: '16px', shape: 'rect' },
)
</script>

<template>
  <span
    class="x-skeleton"
    :class="`x-skeleton--${shape}`"
    :style="{ width, height }"
    aria-hidden="true"
  />
</template>

<style>
.x-skeleton {
  display: block;
  flex: none;
  max-width: 100%;
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-tertiary);
  animation: x-pulse 1.5s ease-in-out infinite;
}
.x-skeleton--text {
  border-radius: var(--x-radius-xs);
}
.x-skeleton--circle {
  border-radius: var(--x-radius-full);
}
</style>
