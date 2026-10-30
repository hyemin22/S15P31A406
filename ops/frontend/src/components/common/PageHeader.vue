<script lang="ts">
import type { RouteLocationRaw } from 'vue-router'

export interface Breadcrumb {
  label: string
  to: RouteLocationRaw
}
</script>

<script setup lang="ts">
import { RouterLink } from 'vue-router'

// 페이지 제목 줄: x-header(h3 크기) 왼쪽에 제목, 오른쪽 끝에 버튼과 위치(breadcrumb)를 둡니다.
// 제목 태그는 구역 제목(h3)보다 한 단계 위인 h2로 둡니다. 설명은 제목 아래 보조 글자로 둡니다.
defineProps<{
  title: string
  breadcrumbs?: Breadcrumb[]
}>()
</script>

<template>
  <div class="page-header">
    <x-header size="h3" as="h2">
      {{ title }}
      <template v-if="$slots.actions" #action>
        <slot name="actions" />
      </template>
      <template v-if="breadcrumbs?.length" #breadcrumb>
        <template v-for="crumb in breadcrumbs" :key="crumb.label">
          <RouterLink :to="crumb.to" class="page-header__crumb">{{ crumb.label }}</RouterLink>
          <x-icon icon="chevron-right" size="xs" />
        </template>
        <span class="page-header__current">{{ title }}</span>
      </template>
    </x-header>
    <div v-if="$slots.description" class="page-header__description">
      <slot name="description" />
    </div>
  </div>
</template>

<style scoped>
.page-header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.page-header__crumb:hover {
  text-decoration: underline;
}
.page-header__current {
  color: var(--x-color-fg-base);
}
.page-header__description {
  color: var(--x-color-fg-tertiary);
}
</style>
