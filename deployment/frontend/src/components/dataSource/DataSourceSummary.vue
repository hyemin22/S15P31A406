<script setup lang="ts">
import { computed } from 'vue'
import type { DataSourcePermission, DataSourceTarget } from '@/api/dataSource'
import {
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  hasWritePermission,
} from '@/api/dataSource'
import { cn } from '@/lib/utils'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 공개 요청·요청 현황·승인 검토 화면이 데이터 소스 한 개를 같은 모양으로 보여 줍니다.
const props = defineProps<{
  dataSource: {
    displayName: string
    target: DataSourceTarget
    key: string | null
    permissions: DataSourcePermission[]
  }
  /** 직전 승인에 없던 데이터 소스 */
  isNew?: boolean
  /** 승인자가 승인하며 제외한 데이터 소스 */
  excluded?: boolean
}>()

/** 종류 · 테이블명(버킷) · 세부 권한 */
const detail = computed(() =>
  [
    DATA_SOURCE_TARGET_LABELS[props.dataSource.target],
    props.dataSource.key,
    props.dataSource.permissions
      .map((permission) => DATA_SOURCE_PERMISSION_LABELS[permission])
      .join(' · '),
  ]
    .filter(Boolean)
    .join(' · '),
)
const writes = computed(() => hasWritePermission(props.dataSource.permissions))
</script>

<template>
  <span class="flex min-w-0 flex-col gap-0.5">
    <span class="flex flex-wrap items-center gap-1.5">
      <span :class="cn('font-medium', excluded && 'text-muted-foreground line-through')">
        {{ dataSource.displayName }}
      </span>
      <StatusBadge v-if="isNew" tone="warning">신규</StatusBadge>
      <StatusBadge v-if="writes" tone="danger">쓰기 권한</StatusBadge>
      <StatusBadge v-if="excluded" tone="neutral">제외</StatusBadge>
    </span>
    <span class="truncate text-caption text-muted-foreground">{{ detail }}</span>
  </span>
</template>
