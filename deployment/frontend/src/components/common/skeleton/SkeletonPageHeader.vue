<script setup lang="ts">
// 제목 줄 스켈레톤: 제목, 설명 한 줄, 오른쪽 버튼과 위치(breadcrumb)
withDefaults(defineProps<{ breadcrumbs?: boolean; action?: boolean }>(), {
  breadcrumbs: true,
  action: false,
})
</script>

<template>
  <div class="skeleton-page-header">
    <div class="skeleton-page-header__title">
      <x-skeleton width="224px" height="24px" />
      <x-skeleton width="288px" />
    </div>
    <div class="skeleton-page-header__end">
      <x-skeleton v-if="action" width="128px" height="28px" />
      <x-skeleton v-if="breadcrumbs" width="160px" />
    </div>
  </div>
</template>

<style scoped>
.skeleton-page-header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--x-spacing-md);
}
.skeleton-page-header__title {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.skeleton-page-header__end {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
}
</style>
