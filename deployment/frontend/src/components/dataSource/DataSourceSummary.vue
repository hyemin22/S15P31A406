<script setup lang="ts">
import { computed } from 'vue'
import type { DataSourcePermission, DataSourceTarget } from '@/api/dataSource'
import {
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  hasWritePermission,
} from '@/api/dataSource'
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
  <span class="data-source-summary">
    <span class="data-source-summary__name-row">
      <span class="data-source-summary__name">{{ dataSource.displayName }}</span>
      <StatusBadge v-if="isNew" tone="warning">신규</StatusBadge>
      <StatusBadge v-if="writes" tone="danger">쓰기 권한</StatusBadge>
    </span>
    <span class="data-source-summary__detail hp-truncate">{{ detail }}</span>
  </span>
</template>

<style scoped>
.data-source-summary {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.data-source-summary__name-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
}
.data-source-summary__name {
  font-weight: 500;
}
.data-source-summary__detail {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
</style>
