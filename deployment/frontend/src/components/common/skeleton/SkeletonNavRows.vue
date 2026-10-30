<script setup lang="ts">
import LoadingRegion from './LoadingRegion.vue'

// 사이드바 · 창 안의 짧은 링크 목록(아이콘과 이름 한 줄) 스켈레톤
withDefaults(defineProps<{ rows?: number; label?: string }>(), {
  rows: 3,
  label: '불러오는 중',
})

const WIDTHS = ['112px', '80px', '96px']
</script>

<template>
  <LoadingRegion :label="label" class="skeleton-nav-rows">
    <div v-for="row in rows" :key="row" class="skeleton-nav-rows__row">
      <x-skeleton width="16px" height="16px" />
      <x-skeleton :width="WIDTHS[(row - 1) % WIDTHS.length]" />
    </div>
  </LoadingRegion>
</template>

<style scoped>
.skeleton-nav-rows {
  gap: var(--x-spacing-2xs);
}
.skeleton-nav-rows__row {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-height: 36px;
  padding: var(--x-spacing-sm) var(--x-spacing-md);
}
</style>
