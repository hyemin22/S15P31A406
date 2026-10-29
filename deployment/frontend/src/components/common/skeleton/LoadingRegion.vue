<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { SKELETON_DELAY_MS, useDelayedLoading } from '@/lib/useDelayedLoading'

// 첫 로딩 동안 실제 화면과 비슷한 스켈레톤을 넣는 자리입니다. 데이터가 오면 화면이 이 자리를 지웁니다.
// 화면 읽기 프로그램에는 바로 「불러오는 중」을 알리고, 스켈레톤은 [delay] 뒤에 보여 줍니다.
const props = withDefaults(
  defineProps<{
    label?: string
    delay?: number
    class?: HTMLAttributes['class']
  }>(),
  {
    label: '불러오는 중',
    delay: SKELETON_DELAY_MS,
  },
)

const visible = useDelayedLoading(() => true, props.delay)
</script>

<template>
  <div aria-busy="true" data-loading class="loading-region" :class="props.class">
    <span role="status" class="sr-only">{{ label }}</span>
    <div v-show="visible" aria-hidden="true" class="loading-region__contents">
      <slot />
    </div>
  </div>
</template>

<style scoped>
/* 페이지 사이 간격(12px)과 같게 둡니다. */
.loading-region {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-width: 0;
}
.loading-region__contents {
  display: contents;
}
</style>
