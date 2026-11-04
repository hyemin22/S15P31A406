<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorMessage } from '@/api/client'
import {
  getRuleOverview,
  type RuleFileItem,
  type RuleOverview,
  type RuleSeverity,
} from '@/api/rule'
import { formatDate, formatHourMinute } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

// 개발 규칙은 플랫폼 Git 저장소에서 고치고, master에 병합되면 CI가 S3에 올립니다(ADR 0040). 이 화면은 조회만 합니다.
const SEVERITY: Record<RuleSeverity, { label: string; tone: StatusTone }> = {
  BLOCK: { label: '차단', tone: 'danger' },
  WARN: { label: '경고', tone: 'warning' },
  INFO: { label: '안내', tone: 'neutral' },
}

const COLUMNS: XTableColumn[] = [
  { key: 'ruleId', label: 'ID', nowrap: true },
  { key: 'title', label: '제목' },
  { key: 'severity', label: '등급', align: 'center', nowrap: true },
  { key: 'appTypes', label: '적용 앱' },
  { key: 'ruleVersion', label: '규칙 버전', align: 'center', nowrap: true },
  { key: 'actions', label: '작업', align: 'center', nowrap: true },
]

const overview = ref<RuleOverview | null>(null)
const loading = ref(false)
const loadError = ref<string | null>(null)
const viewing = ref<RuleFileItem | null>(null)

async function load() {
  loading.value = true
  loadError.value = null
  try {
    overview.value = await getRuleOverview()
  } catch (error) {
    loadError.value = errorMessage(error, '개발 규칙을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <PageHeader title="개발 규칙" />

  <p class="rule-page__notice" role="note">
    AI 에이전트가 get_rules·get_rule로 받는 지금 규칙입니다. 규칙은 플랫폼 Git 저장소의
    development-guardrail/policies에서 고치고, master에 병합되면 자동으로 올라갑니다. Jenkins 배포
    검사는 개발 규칙과 상관없이 동작합니다.
  </p>

  <p v-if="loadError" class="x-fc--error" role="alert">{{ loadError }}</p>

  <SectionCard v-if="overview" title="지금 배포된 규칙">
    <template v-if="overview.uploaded" #actions>
      <span class="x-fc--secondary">
        커밋
        <strong class="x-fc--base">{{ overview.commitSha?.slice(0, 8) ?? '없음' }}</strong>
        <template v-if="overview.uploadedAt">
          · {{ formatDate(overview.uploadedAt) }} {{ formatHourMinute(overview.uploadedAt) }}
          올림
        </template>
      </span>
    </template>
    <p v-if="!overview.uploaded" role="status">
      아직 올라간 규칙이 없습니다. 그동안 AI는 get_rules로 규칙을 받지 못합니다. master 파이프라인의
      upload-rules가 성공하면 여기에 보입니다.
    </p>
    <x-table
      v-else
      :columns="COLUMNS"
      :rows="overview.rules"
      row-key="ruleId"
      grid
      caption="지금 배포된 규칙"
      empty-text="규칙이 없습니다."
    >
      <template #cell-ruleId="{ row }">
        <b>{{ row.ruleId }}</b>
      </template>
      <template #cell-title="{ row }">
        {{ row.title }}
        <span class="rule-table__sub x-fc--secondary">{{ row.path }}</span>
      </template>
      <template #cell-severity="{ row }">
        <StatusBadge :tone="SEVERITY[row.severity as RuleSeverity].tone">
          {{ SEVERITY[row.severity as RuleSeverity].label }}
        </StatusBadge>
      </template>
      <template #cell-appTypes="{ row }">{{ row.appTypes.join(', ') }}</template>
      <template #header-actions><span class="sr-only">작업</span></template>
      <template #cell-actions="{ row }">
        <x-icon-button
          icon="file-search-01"
          shape="borderless"
          size="small"
          :label="`${row.ruleId} 원문 보기`"
          @click="viewing = row as RuleFileItem"
        />
      </template>
    </x-table>
  </SectionCard>

  <LoadingRegion v-if="loading && !overview" label="개발 규칙을 불러오는 중">
    <SkeletonCard :lines="5" />
  </LoadingRegion>

  <x-modal
    :open="viewing !== null"
    size="xlarge"
    :title="viewing ? `${viewing.ruleId} ${viewing.title}` : ''"
    @update:open="(open: boolean) => !open && (viewing = null)"
  >
    <template v-if="viewing">
      <p class="x-fc--secondary">
        version {{ viewing.ruleVersion }} · {{ viewing.severity }} ·
        {{ viewing.appTypes.join(', ') }} · {{ viewing.path }}
      </p>
      <pre class="rule-page__source">{{ viewing.source }}</pre>
    </template>
    <template #action>
      <x-button text="닫기" @click="viewing = null" />
    </template>
  </x-modal>
</template>

<style scoped>
.rule-page__notice {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-accent-blue-tint);
  color: var(--x-color-fg-accent-blue);
}
.rule-table__sub {
  display: block;
  font-size: 12px;
  line-height: 18px;
}
.rule-page__source {
  max-height: 60vh;
  margin: 0;
  overflow: auto;
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-tertiary);
  font-size: 12px;
  white-space: pre-wrap;
}
</style>
