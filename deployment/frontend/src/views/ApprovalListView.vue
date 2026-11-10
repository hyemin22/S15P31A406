<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { ApprovalSummary } from '@/api/approval'
import { getDecidedApprovals, getPendingApprovals } from '@/api/approval'
import { ApiError } from '@/api/http'
import { imageVersion } from '@/api/publishRequest'
import { daysSince, formatDateTime } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'

type ApprovalTab = 'pending' | 'decided'

// 이 날 수 이상 기다린 요청은 대기 일수를 실패 색으로 강조합니다.
const OVERDUE_DAYS = 3

const route = useRoute()
const router = useRouter()

const pending = ref<ApprovalSummary[]>([])
const decided = ref<ApprovalSummary[]>([])
const loadError = ref('')
/** 목록을 받기 전에는 「요청이 없습니다」를 보여 주지 않습니다. */
const loaded = ref(false)

// 검토 화면에서 돌아와도 보던 탭이 남도록 탭을 주소(?tab=decided)에 둡니다.
const tab = computed<ApprovalTab>({
  get: () => (route.query.tab === 'decided' ? 'decided' : 'pending'),
  set: (value) => {
    router.replace({ query: value === 'decided' ? { tab: 'decided' } : {} })
  },
})

function selectTab(value: string | number | undefined) {
  tab.value = value === 'decided' ? 'decided' : 'pending'
}

const PENDING_COLUMNS: XTableColumn[] = [
  { key: 'project', label: '앱' },
  { key: 'requester', label: '요청자', nowrap: true },
  { key: 'change', label: '변경' },
  { key: 'waiting', label: '대기', nowrap: true },
  { key: 'action', label: '작업', align: 'right', width: '88px' },
]

const DECIDED_COLUMNS: XTableColumn[] = [
  { key: 'project', label: '앱' },
  { key: 'requester', label: '요청자', nowrap: true },
  { key: 'status', label: '판정', nowrap: true },
  { key: 'comment', label: '의견' },
  { key: 'reviewer', label: '처리', nowrap: true },
  { key: 'action', label: '작업', align: 'right', width: '88px' },
]

/**
 * 변경 열의 배지: 최초 배포, 업데이트 또는 같은 버전(코드는 그대로이고 공개 범위 · 사용 데이터만 바뀜, S15P31A406-423),
 * 그리고 직전 승인에 없던 데이터 소스 수
 */
function changeLabels(approval: ApprovalSummary): string[] {
  const labels = [
    approval.firstRelease ? '최초 배포' : approval.sameVersion ? '같은 버전' : '업데이트',
  ]
  if (approval.newDataSourceCount > 0) {
    labels.push(`데이터 +${approval.newDataSourceCount}`)
  }
  return labels
}

function reviewLink(approval: ApprovalSummary) {
  return { name: 'approval-review', params: { publishRequestId: approval.publishRequestId } }
}

onMounted(async () => {
  try {
    ;[pending.value, decided.value] = await Promise.all([
      getPendingApprovals(),
      getDecidedApprovals(),
    ])
  } catch (error) {
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '승인 목록을 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loaded.value = true
  }
})
</script>

<template>
  <PageHeader title="배포 승인" data-onboarding="approvals" />

  <p v-if="loadError" role="alert" class="approval-list__error">{{ loadError }}</p>

  <x-tab-box
    data-onboarding="approval-tabs"
    :current-tab="tab"
    label="승인 요청"
    @update:current-tab="selectTab"
  >
    <x-tab value="pending">
      <template #label>
        대기
        <x-badge v-if="loaded" size="small" class="hp-num">{{ pending.length }}</x-badge>
      </template>
      <x-page-contents gap="medium">
        <x-action-bar v-if="loaded" :total="pending.length" />
        <span v-else role="status" class="sr-only">승인 목록을 불러오는 중</span>
        <x-table
          :columns="PENDING_COLUMNS"
          :rows="pending"
          row-key="publishRequestId"
          :loading="!loaded"
          empty-text="승인 대기 중인 요청이 없습니다."
        >
          <template #cell-project="{ row }">
            <b class="approval-list__app">{{ row.projectName }}</b>
            <div class="approval-list__version">{{ imageVersion(row.imageName) }}</div>
          </template>
          <template #cell-requester="{ row }">{{ row.requester.name }}</template>
          <template #cell-change="{ row }">
            <x-box auto-layout="row" contents-gap="xsmall" wrap>
              <StatusBadge
                v-for="label in changeLabels(row)"
                :key="label"
                :tone="label.startsWith('데이터') ? 'warning' : 'info'"
              >
                {{ label }}
              </StatusBadge>
            </x-box>
          </template>
          <template #cell-waiting="{ row }">
            <span
              class="hp-num"
              :class="{ 'approval-list__overdue': daysSince(row.requestedAt) >= OVERDUE_DAYS }"
            >
              {{ daysSince(row.requestedAt) }}일
            </span>
          </template>
          <template #header-action><span class="sr-only">작업</span></template>
          <template #cell-action="{ row }">
            <x-button color="primary" size="small" text="검토" :to="reviewLink(row)" />
          </template>
        </x-table>
      </x-page-contents>
    </x-tab>

    <x-tab value="decided" label="처리 완료">
      <x-page-contents gap="medium">
        <x-action-bar v-if="loaded" :total="decided.length" />
        <span v-else role="status" class="sr-only">승인 목록을 불러오는 중</span>
        <x-table
          :columns="DECIDED_COLUMNS"
          :rows="decided"
          row-key="publishRequestId"
          :loading="!loaded"
          empty-text="처리한 요청이 없습니다."
        >
          <template #cell-project="{ row }">
            <b class="approval-list__app">{{ row.projectName }}</b>
            <div class="approval-list__version">{{ imageVersion(row.imageName) }}</div>
          </template>
          <template #cell-requester="{ row }">{{ row.requester.name }}</template>
          <template #cell-status="{ row }">
            <ApprovalStatusBadge :status="row.status" />
          </template>
          <template #cell-comment="{ row }">
            <span class="approval-list__comment hp-truncate" :title="row.reviewerComment ?? ''">
              {{ row.reviewerComment ?? '-' }}
            </span>
          </template>
          <template #cell-reviewer="{ row }">
            {{ row.reviewer?.name }}
            <div v-if="row.closedAt" class="approval-list__version">
              {{ formatDateTime(row.closedAt) }}
            </div>
          </template>
          <template #header-action><span class="sr-only">작업</span></template>
          <template #cell-action="{ row }">
            <x-button size="small" text="보기" :to="reviewLink(row)" />
          </template>
        </x-table>
      </x-page-contents>
    </x-tab>
  </x-tab-box>
</template>

<style scoped>
.approval-list__error {
  color: var(--x-color-fg-error);
}
.approval-list__app {
  font-weight: 700;
}
.approval-list__version {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.approval-list__overdue {
  color: var(--x-color-fg-error);
  font-weight: 700;
}
.approval-list__comment {
  display: block;
  max-width: 360px;
}
</style>
