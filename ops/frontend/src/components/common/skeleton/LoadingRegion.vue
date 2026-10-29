<script setup lang="ts">
import { SKELETON_DELAY_MS, useDelayedLoading } from '@/composables/useDelayedLoading'

// 첫 로딩 동안 실제 화면과 비슷한 스켈레톤을 넣는 자리입니다. 데이터가 오면 화면이 이 자리를 지웁니다.
// 화면 읽기 프로그램에는 바로 「불러오는 중」을 알리고, 스켈레톤은 [delay] 뒤에 보여 줍니다.
const props = withDefaults(
  defineProps<{
    label?: string
    delay?: number
  }>(),
  {
    label: '불러오는 중',
    delay: SKELETON_DELAY_MS,
  },
)

const visible = useDelayedLoading(() => true, props.delay)
</script>

<template>
  <div aria-busy="true" data-loading class="loading-region">
    <span role="status" class="sr-only">{{ label }}</span>
    <div v-show="visible" aria-hidden="true" class="loading-region__contents">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.loading-region {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.loading-region__contents {
  display: contents;
}
</style>
