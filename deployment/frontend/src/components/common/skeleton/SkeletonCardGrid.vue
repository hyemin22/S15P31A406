<script setup lang="ts">
import { Skeleton } from '@/components/ui/skeleton'

// 앱 카드 그리드 스켈레톤: 대표 이미지, 이름, 설명 두 줄, 버튼
withDefaults(defineProps<{ count?: number }>(), { count: 6 })
</script>

<template>
  <ul class="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">
    <li v-for="card in count" :key="card">
      <div class="flex h-full flex-col gap-3 rounded-xl border bg-card p-5">
        <Skeleton class="aspect-video w-full rounded-lg" />
        <div class="flex items-center justify-between gap-2">
          <Skeleton class="h-5 w-32" />
          <Skeleton class="h-5 w-14" />
        </div>
        <Skeleton class="h-4 w-full" />
        <Skeleton class="h-4 w-2/3" />
        <div class="flex justify-end gap-2">
          <Skeleton class="h-8 w-14" />
          <Skeleton class="h-8 w-14" />
        </div>
      </div>
    </li>
  </ul>
</template>
