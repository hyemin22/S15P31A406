<script setup lang="ts">
import type { HTMLAttributes } from 'vue'

// 목록 행 스켈레톤: 왼쪽에 배지 줄과 이름, 오른쪽에 버튼 하나
const props = withDefaults(
  defineProps<{
    rows?: number
    /** 오른쪽 버튼 자리를 둘지 */
    action?: boolean
    class?: HTMLAttributes['class']
    rowClass?: HTMLAttributes['class']
  }>(),
  {
    rows: 3,
    action: true,
  },
)
</script>

<template>
  <ul class="skeleton-list" :class="props.class">
    <li v-for="row in rows" :key="row" class="skeleton-list__row" :class="props.rowClass">
      <div class="skeleton-list__main">
        <x-box auto-layout="row" contents-gap="small">
          <x-skeleton width="64px" height="20px" shape="circle" />
          <x-skeleton width="48px" height="20px" shape="circle" />
        </x-box>
        <x-skeleton :width="row % 2 ? '192px' : '144px'" height="20px" />
      </div>
      <x-skeleton v-if="action" width="112px" height="28px" />
    </li>
  </ul>
</template>

<style scoped>
.skeleton-list__row {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-lg);
  padding: var(--x-spacing-md) 0;
}
.skeleton-list__row + .skeleton-list__row {
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.skeleton-list__main {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
</style>
