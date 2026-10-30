<script lang="ts">
import type { RouteLocationRaw } from 'vue-router'

export interface Breadcrumb {
  label: string
  to: RouteLocationRaw
}
</script>

<script setup lang="ts">
import { RouterLink } from 'vue-router'

defineProps<{
  title: string
  breadcrumbs?: Breadcrumb[]
}>()
</script>

<template>
  <div class="page-header">
    <x-header size="h3" as="h1" :text="title">
      <!-- 제목 바로 옆에 둘 작은 버튼(예: 즐겨찾기 별표) -->
      <template v-if="$slots['title-after']" #icons>
        <slot name="title-after" />
      </template>
      <!-- 오른쪽 끝: 화면 버튼 다음에 위치(breadcrumb). 위치 목록의 이름은 기존 화면처럼 「위치」입니다. -->
      <template v-if="$slots.actions || breadcrumbs?.length" #action>
        <slot name="actions" />
        <nav v-if="breadcrumbs?.length" aria-label="위치" class="page-header__breadcrumb">
          <template v-for="crumb in breadcrumbs" :key="crumb.label">
            <RouterLink :to="crumb.to" class="page-header__crumb">{{ crumb.label }}</RouterLink>
            <x-icon icon="chevron-right" size="xs" />
          </template>
          <span class="page-header__current">{{ title }}</span>
        </nav>
      </template>
    </x-header>
    <slot name="description" />
  </div>
</template>

<style scoped>
.page-header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.page-header :deep(.x-header__end) {
  flex-wrap: wrap;
  justify-content: flex-end;
}
.page-header__breadcrumb {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-neutral);
  font-size: 13px;
  font-weight: 500;
  line-height: 18px;
}
.page-header__crumb:hover {
  color: var(--x-color-fg-base);
  text-decoration: underline;
}
.page-header__current {
  color: var(--x-color-fg-secondary);
}
</style>
