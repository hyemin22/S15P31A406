<script setup lang="ts">
import { Skeleton } from '@/components/ui/skeleton'

// 제목 줄 스켈레톤: 위치(브레드크럼), 제목, 설명 한 줄, 오른쪽 버튼
withDefaults(defineProps<{ breadcrumbs?: boolean; action?: boolean }>(), {
  breadcrumbs: true,
  action: false,
})
</script>

<template>
  <div class="flex flex-wrap items-end justify-between gap-4">
    <div class="flex flex-col gap-2">
      <Skeleton v-if="breadcrumbs" class="h-4 w-40" />
      <Skeleton class="h-8 w-56" />
      <Skeleton class="h-4 w-72 max-w-full" />
    </div>
    <Skeleton v-if="action" class="h-10 w-32" />
  </div>
</template>
