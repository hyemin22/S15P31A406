<script lang="ts">
import type { RouteLocationRaw } from 'vue-router'

export interface Breadcrumb {
  label: string
  to: RouteLocationRaw
}
</script>

<script setup lang="ts">
import { RouterLink } from 'vue-router'
import { ChevronRightIcon } from '@lucide/vue'

defineProps<{
  title: string
  breadcrumbs?: Breadcrumb[]
}>()
</script>

<template>
  <div class="flex flex-wrap items-end justify-between gap-4">
    <div class="flex flex-col gap-1">
      <nav
        v-if="breadcrumbs?.length"
        aria-label="위치"
        class="flex items-center gap-1.5 text-caption text-muted-foreground"
      >
        <template v-for="crumb in breadcrumbs" :key="crumb.label">
          <RouterLink :to="crumb.to" class="hover:underline">{{ crumb.label }}</RouterLink>
          <ChevronRightIcon class="size-3.5" aria-hidden="true" />
        </template>
        <span class="text-foreground">{{ title }}</span>
      </nav>
      <div class="flex items-center gap-1">
        <h2 class="text-page-title font-bold tracking-[-0.3px]">{{ title }}</h2>
        <!-- 제목 바로 옆에 둘 작은 버튼(예: 즐겨찾기 별표) -->
        <slot name="title-after" />
      </div>
      <slot name="description" />
    </div>
    <slot name="actions" />
  </div>
</template>
