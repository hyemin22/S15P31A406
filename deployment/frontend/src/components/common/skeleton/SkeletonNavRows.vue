<script setup lang="ts">
import { Skeleton } from '@/components/ui/skeleton'
import LoadingRegion from './LoadingRegion.vue'

// 사이드바 · 창 안의 짧은 링크 목록(아이콘과 이름 한 줄) 스켈레톤
withDefaults(defineProps<{ rows?: number; label?: string }>(), {
  rows: 3,
  label: '불러오는 중',
})

const WIDTHS = ['w-28', 'w-20', 'w-24']
</script>

<template>
  <LoadingRegion :label="label" class="gap-0.5">
    <div v-for="row in rows" :key="row" class="flex min-h-9 items-center gap-2 px-3 py-2">
      <Skeleton class="size-4 shrink-0" />
      <Skeleton :class="['h-4', WIDTHS[(row - 1) % WIDTHS.length]]" />
    </div>
  </LoadingRegion>
</template>
