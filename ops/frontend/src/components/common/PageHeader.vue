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
        class="flex items-center gap-1.5 text-[13px] leading-5 text-muted-foreground"
      >
        <template v-for="crumb in breadcrumbs" :key="crumb.label">
          <RouterLink :to="crumb.to" class="hover:underline">{{ crumb.label }}</RouterLink>
          <ChevronRightIcon class="size-3.5" aria-hidden="true" />
        </template>
        <span class="text-foreground">{{ title }}</span>
      </nav>
      <h2 class="text-[26px] leading-9 font-bold tracking-[-0.3px]">{{ title }}</h2>
      <slot name="description" />
    </div>
    <slot name="actions" />
  </div>
</template>
