<script setup lang="ts">
import { computed } from 'vue'
import type { TrivyResult, TrivyStatus } from '@/api/approval'
import { formatDateTime } from '@/lib/format'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import ExternalLink from '@/components/common/ExternalLink.vue'

const props = defineProps<{
  /** 검사 중이면 null */
  result: TrivyResult | null | undefined
  /** 심사 중인 요청이면 true. 끝난 요청은 다시 검사하지 않습니다. */
  pending: boolean
  /** 「보안 검사 다시 하기」를 보내는 중 */
  rescanning?: boolean
}>()

defineEmits<{ rescan: [] }>()

/**
 * 공개 요청 때 다시 돌린 Trivy 취약점 검사 결과(ADR 0047 결정 2). 실패 기준(고칠 버전이 있는 CRITICAL·HIGH)에 해당하는
 * 취약점은 맨 위 빨간 안내 상자와 표의 「실패 기준」 배지로 눈에 띄게 보여 줍니다. 결과는 공개를 막지 않고 승인자가 판단합니다.
 */
const STATUS: Record<TrivyStatus, { tone: StatusTone; label: string }> = {
  PASS: { tone: 'success', label: '취약점 없음' },
  WARN: { tone: 'warning', label: '경고' },
  FAIL: { tone: 'danger', label: '실패 기준 해당' },
  ERROR: { tone: 'danger', label: '검사하지 못함' },
}

const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'UNKNOWN']

const COLUMNS = [
  { key: 'severity', label: '심각도', width: '96px', nowrap: true },
  { key: 'id', label: '취약점' },
  { key: 'package', label: '패키지 · 버전' },
  { key: 'target', label: '위치' },
]

const badge = computed(() =>
  props.result
    ? STATUS[props.result.status]
    : props.pending
      ? { tone: 'info' as StatusTone, label: '검사 중' }
      : null,
)

const blockingCount = computed(
  () => props.result?.findings.filter((finding) => finding.blocking).length ?? 0,
)

/** 실패 기준 해당을 먼저, 그다음은 받은 순서(심각도 순)로 보여 줍니다. */
const rows = computed(() => {
  const findings = props.result?.findings ?? []
  return [...findings.filter((f) => f.blocking), ...findings.filter((f) => !f.blocking)].map(
    (finding, index) => ({ ...finding, key: `${index}-${finding.id}` }),
  )
})

const totalCount = computed(() =>
  Object.values(props.result?.summary ?? {}).reduce((sum, count) => sum + count, 0),
)

/** 받은 항목이 전체보다 적으면(최대 200건) 나머지는 건수로만 압니다. */
const truncated = computed(() => totalCount.value > (props.result?.findings.length ?? 0))

function severityTone(severity: string): StatusTone {
  return severity === 'CRITICAL' || severity === 'HIGH'
    ? 'danger'
    : severity === 'MEDIUM'
      ? 'warning'
      : 'neutral'
}
</script>

<template>
  <SectionCard title="보안 검사(Trivy)" data-testid="trivy-result">
    <template #actions>
      <StatusBadge v-if="badge" :tone="badge.tone">{{ badge.label }}</StatusBadge>
    </template>

    <p v-if="!result && !pending" class="trivy-result__muted">보안 검사 결과가 없는 요청입니다.</p>

    <template v-else-if="!result">
      <NoticeBox title="취약점을 검사하는 중입니다">
        <p class="hp-fs--sm">
          공개할 버전과 의존성을 지금 기준의 취약점 DB로 검사합니다. 보통 몇 분 걸리고, 결과가
          나오면 승인할 수 있습니다.
        </p>
      </NoticeBox>
      <x-box auto-layout="row" align="center" contents-gap="small" wrap>
        <span class="trivy-result__muted hp-fs--sm"
          >결과가 오지 않으면 다시 검사할 수 있습니다.</span
        >
        <x-button
          size="small"
          icon="refresh-cw-01"
          text="보안 검사 다시 하기"
          :disabled="rescanning"
          @click="$emit('rescan')"
        />
      </x-box>
    </template>

    <template v-else-if="result.status === 'ERROR'">
      <NoticeBox tone="error" title="보안 검사를 하지 못했습니다">
        <p class="hp-fs--sm">{{ result.error ?? '검사 중 오류가 났습니다.' }}</p>
        <p class="hp-fs--sm">
          시스템 문제라 결과 없이는 승인할 수 없습니다. 다시 검사해 결과를 받아 주세요.
        </p>
      </NoticeBox>
      <x-box v-if="pending" auto-layout="row" justify="start">
        <x-button
          shape="solid"
          color="primary"
          size="small"
          icon="refresh-cw-01"
          text="보안 검사 다시 하기"
          :disabled="rescanning"
          @click="$emit('rescan')"
        />
      </x-box>
    </template>

    <template v-else>
      <NoticeBox
        v-if="result.status === 'FAIL'"
        tone="error"
        :title="`실패 기준에 해당하는 취약점 ${blockingCount}건`"
        data-testid="trivy-blocking-notice"
      >
        <p class="hp-fs--sm">
          확인용 배포 뒤 새로 알려진, 고칠 버전이 있는 Critical · High 취약점입니다. 확인용 배포라면
          빌드가 실패했을 항목이니 보완 요청으로 버전을 올리게 할지 판단해 주세요.
        </p>
      </NoticeBox>
      <p v-else-if="result.status === 'WARN'" class="trivy-result__muted hp-fs--sm">
        실패 기준에 해당하는 취약점은 없고, 경고(Medium 이하 또는 고칠 버전이 없는 취약점)만
        있습니다.
      </p>
      <p v-else class="trivy-result__muted hp-fs--sm">알려진 취약점이 없습니다.</p>

      <ul class="trivy-result__summary" aria-label="심각도별 건수">
        <li v-for="severity in SEVERITIES" :key="severity">
          <span class="trivy-result__muted">{{ severity }}</span>
          <strong>{{ result.summary[severity] ?? 0 }}</strong>
        </li>
      </ul>

      <div v-if="rows.length > 0" class="trivy-result__table">
        <x-table :columns="COLUMNS" :rows="rows" row-key="key" caption="찾은 취약점">
          <template #cell-severity="{ row }">
            <x-box auto-layout="column" contents-gap="xsmall" align="start">
              <StatusBadge :tone="severityTone(row.severity)">{{ row.severity }}</StatusBadge>
              <x-badge v-if="row.blocking" color="error" size="small">실패 기준</x-badge>
            </x-box>
          </template>
          <template #cell-id="{ row }">
            <span class="hp-fw--medium">{{ row.id }}</span>
            <span v-if="row.title" class="trivy-result__muted trivy-result__title">{{
              row.title
            }}</span>
          </template>
          <template #cell-package="{ row }">
            <span>{{ row.package ?? '-' }}</span>
            <span class="trivy-result__muted trivy-result__title">
              {{ row.installedVersion ?? '?' }} →
              {{ row.fixedVersion ?? '고칠 버전 없음' }}
            </span>
          </template>
          <template #cell-target="{ row }">
            <span class="trivy-result__target">{{ row.target ?? '-' }}</span>
          </template>
        </x-table>
      </div>
      <p v-if="truncated" class="trivy-result__muted hp-fs--sm">
        전체 {{ totalCount }}건 중 심각도 순으로 {{ result.findings.length }}건만 보여 줍니다.
      </p>
    </template>

    <dl v-if="result && result.status !== 'ERROR'" class="trivy-result__meta hp-fs--sm">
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
      <template v-if="result.buildUrl">
        <dt>빌드 기록</dt>
        <dd><ExternalLink :href="result.buildUrl">Jenkins에서 보기</ExternalLink></dd>
      </template>
    </dl>
  </SectionCard>
</template>

<style scoped>
.trivy-result__muted {
  color: var(--x-color-fg-secondary);
}
.trivy-result__summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm) var(--x-spacing-lg);
}
.trivy-result__summary li {
  display: inline-flex;
  align-items: baseline;
  gap: var(--x-spacing-xs);
}
.trivy-result__table {
  max-height: 480px;
  overflow: auto;
}
.trivy-result__title {
  display: block;
  font-size: 12px;
}
.trivy-result__target {
  overflow-wrap: anywhere;
}
.trivy-result__meta {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  gap: var(--x-spacing-xs) 0;
  color: var(--x-color-fg-secondary);
}
.trivy-result__meta dd {
  color: var(--x-color-fg-base);
}
</style>
