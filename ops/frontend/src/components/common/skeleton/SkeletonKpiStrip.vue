<script setup lang="ts">
import { Skeleton } from '@/components/ui/skeleton'
import KpiStrip from '../KpiStrip.vue'

// 요약 띠(KpiStrip) 스켈레톤: 칸마다 이름과 숫자
withDefaults(defineProps<{ count?: number }>(), { count: 4 })
</script>

<template>
  <KpiStrip>
    <div
      v-for="item in count"
      :key="item"
      class="flex min-w-[150px] flex-1 flex-col gap-2 border-l px-6 py-4 first:border-l-0"
    >
      <Skeleton class="h-4 w-12" />
      <Skeleton class="h-8 w-16" />
    </div>
  </KpiStrip>
</template>
