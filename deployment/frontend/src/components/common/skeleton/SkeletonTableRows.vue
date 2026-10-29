<script setup lang="ts">
import { SKELETON_DELAY_MS, useDelayedLoading } from '@/lib/useDelayedLoading'

// 표 본문(<tbody>) 안에 넣는 행 스켈레톤. 표 머리줄은 그대로 두고 칸 수만큼 막대를 채웁니다.
// 로딩 중인 표에는 화면이 aria-busy를 붙입니다. x-table을 쓰는 화면은 loading prop으로 같은 자리를 그립니다.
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

const WIDTHS = ['75%', '50%', '67%', '33%']
const visible = useDelayedLoading(() => true, props.delay)
</script>

<template>
  <!-- 화면에 이미 로딩 안내가 있으면 label을 비워 같은 말을 두 번 읽지 않게 합니다. -->
  <tr v-if="label" class="skeleton-table-rows__status">
    <td :colspan="columns">
      <span role="status" class="sr-only">{{ label }}</span>
    </td>
  </tr>
  <template v-if="visible">
    <tr v-for="row in rows" :key="row" aria-hidden="true" data-skeleton-row>
      <td v-for="column in columns" :key="column" class="skeleton-table-rows__cell">
        <x-skeleton :width="WIDTHS[(row + column) % WIDTHS.length]" height="14px" />
      </td>
    </tr>
  </template>
</template>

<style scoped>
.skeleton-table-rows__status td {
  height: 0;
  padding: 0;
  border: 0;
}
.skeleton-table-rows__cell {
  height: 35px;
  padding: var(--x-spacing-xs) var(--x-spacing-md);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
}
</style>
