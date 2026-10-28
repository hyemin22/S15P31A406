<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '@/lib/utils'
import { Skeleton } from '@/components/ui/skeleton'

// 목록 행 스켈레톤: 왼쪽에 배지 줄과 이름, 오른쪽에 버튼 하나
const props = withDefaults(
  defineProps<{
    rows?: number
    /** 오른쪽 버튼 자리를 둘지 */
    action?: boolean
    class?: HTMLAttributes['class']
    rowClass?: HTMLAttributes['class']
  }>(),
  {
    rows: 3,
    action: true,
  },
)
</script>

<template>
  <ul :class="cn('divide-y', props.class)">
    <li
      v-for="row in rows"
      :key="row"
      :class="cn('flex items-center gap-4 px-6 py-4', props.rowClass)"
    >
      <div class="flex min-w-0 flex-1 flex-col gap-2">
        <div class="flex gap-2">
          <Skeleton class="h-5 w-16 rounded-full" />
          <Skeleton class="h-5 w-12 rounded-full" />
        </div>
        <Skeleton :class="cn('h-5', row % 2 ? 'w-48' : 'w-36')" />
      </div>
      <Skeleton v-if="action" class="h-8 w-28" />
    </li>
  </ul>
</template>
