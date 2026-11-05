<script setup lang="ts">
import { computed } from 'vue'
import type { TrivyResult } from '@/api/approval'
import { formatDateTime } from '@/lib/format'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

/**
 * Trivy 검사 결과의 심각도별 건수, 취약점 표, 검사 정보를 보여 줍니다. 상태(PASS · WARN · FAIL)별 안내는 감싸는 쪽이 보는 사람에 맞춰 붙입니다.
 * 승인 상세(APR-02), 확인용 배포 보안 검사(DEP-17), 공개 요청 현황(DEP-18)이 함께 씁니다. ERROR 결과는 넘기지 않습니다.
 * 실패 기준(고칠 버전이 있는 CRITICAL · HIGH)에 해당하는 취약점은 표 맨 위에 「실패 기준」 배지와 함께 보여 줍니다.
 */
const props = defineProps<{
  result: TrivyResult
}>()

const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'UNKNOWN']

const COLUMNS = [
  { key: 'severity', label: '심각도', width: '96px', nowrap: true },
  { key: 'id', label: '취약점' },
  { key: 'package', label: '패키지 · 버전' },
  { key: 'target', label: '위치' },
]

/** 실패 기준 해당을 먼저, 그다음은 받은 순서(심각도 순)로 보여 줍니다. */
const rows = computed(() => {
  const findings = props.result.findings
  return [...findings.filter((f) => f.blocking), ...findings.filter((f) => !f.blocking)].map(
    (finding, index) => ({ ...finding, key: `${index}-${finding.id}` }),
  )
})

const totalCount = computed(() =>
  Object.values(props.result.summary).reduce((sum, count) => sum + count, 0),
)

/** 받은 항목이 전체보다 적으면(최대 200건) 나머지는 건수로만 압니다. */
const truncated = computed(() => totalCount.value > props.result.findings.length)

function severityTone(severity: string): StatusTone {
  return severity === 'CRITICAL' || severity === 'HIGH'
    ? 'danger'
    : severity === 'MEDIUM'
      ? 'warning'
      : 'neutral'
}
</script>

<template>
  <ul class="trivy-details__summary" aria-label="심각도별 건수">
    <li v-for="severity in SEVERITIES" :key="severity">
      <span class="trivy-details__muted">{{ severity }}</span>
      <strong>{{ result.summary[severity] ?? 0 }}</strong>
    </li>
  </ul>

  <div v-if="rows.length > 0" class="trivy-details__table">
    <x-table :columns="COLUMNS" :rows="rows" row-key="key" caption="찾은 취약점">
      <template #cell-severity="{ row }">
        <x-box auto-layout="column" contents-gap="xsmall" align="start">
          <StatusBadge :tone="severityTone(row.severity)">{{ row.severity }}</StatusBadge>
          <x-badge v-if="row.blocking" color="error" size="small">실패 기준</x-badge>
        </x-box>
      </template>
      <template #cell-id="{ row }">
        <span class="hp-fw--medium">{{ row.id }}</span>
        <span v-if="row.title" class="trivy-details__muted trivy-details__title">{{
          row.title
        }}</span>
      </template>
      <template #cell-package="{ row }">
        <span>{{ row.package ?? '-' }}</span>
        <span class="trivy-details__muted trivy-details__title">
          {{ row.installedVersion ?? '?' }} →
          {{ row.fixedVersion ?? '고칠 버전 없음' }}
        </span>
      </template>
      <template #cell-target="{ row }">
        <span class="trivy-details__target">{{ row.target ?? '-' }}</span>
      </template>
    </x-table>
  </div>
  <p v-if="truncated" class="trivy-details__muted hp-fs--sm">
    전체 {{ totalCount }}건 중 심각도 순으로 {{ result.findings.length }}건만 보여 줍니다.
  </p>

  <dl class="trivy-details__meta hp-fs--sm">
    <template v-if="result.scannedAt">
      <dt>검사 일시</dt>
      <dd>{{ formatDateTime(result.scannedAt) }}</dd>
    </template>
    <template v-if="result.dbUpdatedAt">
      <dt>취약점 DB</dt>
      <dd>{{ formatDateTime(result.dbUpdatedAt) }} 갱신</dd>
    </template>
    <template v-if="result.trivyVersion">
      <dt>Trivy</dt>
      <dd>{{ result.trivyVersion }}</dd>
    </template>
  </dl>
</template>

<style scoped>
.trivy-details__muted {
  color: var(--x-color-fg-secondary);
}
.trivy-details__summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm) var(--x-spacing-lg);
}
.trivy-details__summary li {
  display: inline-flex;
  align-items: baseline;
  gap: var(--x-spacing-xs);
}
.trivy-details__table {
  max-height: 480px;
  overflow: auto;
}
.trivy-details__title {
  display: block;
  font-size: 12px;
}
.trivy-details__target {
  overflow-wrap: anywhere;
}
.trivy-details__meta {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  gap: var(--x-spacing-xs) 0;
  color: var(--x-color-fg-secondary);
}
.trivy-details__meta dd {
  color: var(--x-color-fg-base);
}
</style>
