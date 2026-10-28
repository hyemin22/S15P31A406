<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '@/lib/utils'
import { Skeleton } from '@/components/ui/skeleton'

// SectionCard 모양의 스켈레톤: 제목 줄과 본문 몇 줄
const props = withDefaults(
  defineProps<{
    lines?: number
    /** 제목 줄을 둘지 */
    header?: boolean
    class?: HTMLAttributes['class']
  }>(),
  {
    lines: 3,
    header: true,
  },
)

const WIDTHS = ['w-full', 'w-5/6', 'w-2/3', 'w-3/4']
</script>

<template>
  <div :class="cn('flex flex-col rounded-xl border bg-card', props.class)">
    <div v-if="header" class="border-b px-6 py-4">
      <Skeleton class="h-6 w-28" />
    </div>
    <div class="flex flex-col gap-3 p-6">
      <Skeleton
        v-for="line in lines"
        :key="line"
        :class="['h-4', WIDTHS[(line - 1) % WIDTHS.length]]"
      />
      <slot />
    </div>
  </div>
</template>
