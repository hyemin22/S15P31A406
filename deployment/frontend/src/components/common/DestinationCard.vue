<script setup lang="ts">
import type { Component } from 'vue'
import { RouterLink } from 'vue-router'
import { ArrowRight } from '@lucide/vue'

// 내 정보 화면의 이동 카드. 이 앱 안의 화면은 to, 다른 앱은 href(같은 탭)로 엽니다.
defineProps<{
  title: string
  description: string
  icon: Component
  to?: string
  href?: string
}>()
</script>

<template>
  <component
    :is="to ? RouterLink : 'a'"
    v-bind="to ? { to } : { href }"
    class="group flex items-center gap-3 rounded-lg border bg-card p-4 text-left outline-none transition-colors hover:border-brand hover:bg-brand-soft focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50"
  >
    <component :is="icon" class="size-5 shrink-0 text-brand" aria-hidden="true" />
    <span class="min-w-0 flex-1">
      <span class="block font-semibold">{{ title }}</span>
      <span class="mt-0.5 block text-xs text-muted-foreground">{{ description }}</span>
    </span>
    <ArrowRight
      class="size-4 shrink-0 text-muted-foreground group-hover:text-brand"
      aria-hidden="true"
    />
  </component>
</template>
