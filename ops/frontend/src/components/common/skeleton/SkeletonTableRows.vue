<script setup lang="ts">
import { SKELETON_DELAY_MS, useDelayedLoading } from '@/composables/useDelayedLoading'
import { Skeleton } from '@/components/ui/skeleton'
import { TableCell, TableRow } from '@/components/ui/table'

// 표 본문(TableBody) 안에 넣는 행 스켈레톤. 표 머리줄은 그대로 두고 칸 수만큼 막대를 채웁니다.
// 로딩 중인 표에는 화면이 aria-busy를 붙입니다.
const props = withDefaults(
  defineProps<{
    columns: number
    rows?: number
    label?: string
    delay?: number
  }>(),
  {
    rows: 5,
    label: '불러오는 중',
    delay: SKELETON_DELAY_MS,
  },
)

const WIDTHS = ['w-3/4', 'w-1/2', 'w-2/3', 'w-1/3']
const visible = useDelayedLoading(() => true, props.delay)
</script>

<template>
  <!-- 화면에 이미 로딩 안내가 있으면 label을 비워 같은 말을 두 번 읽지 않게 합니다. -->
  <TableRow v-if="label" class="border-0 hover:bg-transparent">
    <TableCell :colspan="columns" class="h-0 p-0">
      <span role="status" class="sr-only">{{ label }}</span>
    </TableCell>
  </TableRow>
  <template v-if="visible">
    <TableRow v-for="row in rows" :key="row" aria-hidden="true" data-skeleton-row>
      <TableCell v-for="column in columns" :key="column" class="px-6 py-3">
        <Skeleton :class="['h-4', WIDTHS[(row + column) % WIDTHS.length]]" />
      </TableCell>
    </TableRow>
  </template>
</template>
