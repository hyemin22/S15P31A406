<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { memberLabel } from '@/lib/member'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useIntervalFn } from '@vueuse/core'
import type { AppType, CleanupItem, Env, Operation } from '@/api/lifecycle'
import { getCleanupList } from '@/api/lifecycle'
import type {
  AppStatus,
  Health,
  OverviewSummary,
  ServiceListItem,
  ServiceListQuery,
} from '@/api/service'
import { getOverviewSummary, getServiceList } from '@/api/service'
import { errorMessage } from '@/api/client'
import { formatMonthDay, formatMonthDayTime, formatNumber } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import ListPagination from '@/components/common/ListPagination.vue'
import KpiItem from '@/components/common/KpiItem.vue'
import KpiStrip from '@/components/common/KpiStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonKpiStrip from '@/components/common/skeleton/SkeletonKpiStrip.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import {
  HEALTH_INFO,
  OPERATION_LABEL,
  STATUS_INFO,
  TYPE_FILTER,
  TYPE_LABEL,
} from '@/components/common/serviceLabels'

// 기능 명세서 9.1.1·9.1.2: 요약 카드와 목록은 30초마다 갱신하고, 필터·정렬·페이지는 URL 쿼리에 둡니다(code.md §3).
const REFRESH_MS = 30_000
const PAGE_SIZE = 20
// 남은 일수가 이 값 이하면 강조합니다(기능 명세서 9.3.13).
const URGENT_DAYS = 3
// 드롭다운의 '전체' 항목은 별도 값으로 둡니다.
const ALL = 'ALL'
const REVIEWING = 'REVIEWING'

const APP_STATUSES: AppStatus[] = ['DEVELOPING', 'OPERATING', 'STOPPED', 'ARCHIVED', 'DISPOSED']
// 상태 필터에서 고를 수 있는 상태. 삭제(DISPOSED)된 앱은 할 수 있는 동작이 없어 목록에 보이지 않습니다(알림 링크로 상세만 엶).
// 이전 보관(ARCHIVED) 앱은 중단으로 보여 주고, 중단을 고르면 서버가 함께 조회합니다(OPS-01).
const FILTER_STATUSES: AppStatus[] = ['DEVELOPING', 'OPERATING', 'STOPPED']
// 앱 타입 필터는 정적 앱·풀스택 앱 둘이고, 조회할 때 지난 값까지 넓힙니다([TYPE_FILTER], S15P31A406-524).
const APP_TYPES = Object.keys(TYPE_FILTER) as (keyof typeof TYPE_FILTER)[]
const HEALTHS: Health[] = ['HEALTHY', 'UNHEALTHY', 'STARTING', 'UNKNOWN', 'NOT_APPLICABLE']

// 카드를 누르면 거는 조건. 카드끼리 섞이지 않게 상태·헬스·정리 단계 쿼리만 씁니다(기능 명세서 9.1.1).
// 중단 카드는 정리 현황(LC-01)으로 단계 날짜와 함께 보여 줍니다(stage 쿼리). 미접속 단계는 화면에 보이지 않습니다.
type Card = 'ALL' | 'RUNNING' | 'UNHEALTHY' | 'STOPPED'
type CardQueryKey = 'status' | 'health' | 'stage'
const CARD_QUERY_KEYS: CardQueryKey[] = ['status', 'health', 'stage']
const CARD_QUERY: Record<Card, Partial<Record<CardQueryKey, string>>> = {
  ALL: {},
  RUNNING: { status: 'DEVELOPING,OPERATING' },
  UNHEALTHY: { health: 'UNHEALTHY' },
  STOPPED: { stage: 'STOPPED' },
}
const CARDS: Card[] = ['ALL', 'RUNNING', 'UNHEALTHY', 'STOPPED']

/** 정리 단계 표의 열 이름: 단계 진입일, 다음 단계 예정일 */
const STAGE_COLUMNS: Record<CleanupStageCard, { entered: string; next: string }> = {
  STOPPED: { entered: '중단일', next: '삭제 예정일' },
}
type CleanupStageCard = 'STOPPED'
const CLEANUP_STAGES: CleanupStageCard[] = ['STOPPED']

const route = useRoute()
const router = useRouter()

function queryText(key: string): string {
  const value = route.query[key]
  return typeof value === 'string' ? value : ''
}

function pick<T extends string>(allowed: readonly T[], value: string): T | undefined {
  return allowed.find((item) => item === value)
}

function pickAll<T extends string>(allowed: readonly T[], value: string): T[] {
  return value.split(',').flatMap((item) => {
    const found = pick(allowed, item)
    return found ? [found] : []
  })
}

/** 중단 카드를 고르면 정리 단계 표를 보여 줍니다. */
const stage = computed<CleanupStageCard | null>(
  () => pick(CLEANUP_STAGES, queryText('stage')) ?? null,
)

const listQuery = computed<ServiceListQuery>(() => {
  return {
    status: pickAll(APP_STATUSES, queryText('status')),
    types: pickAll(APP_TYPES, queryText('type')),
    reviewing: queryText('reviewing') === 'true',
    inactive: null,
    health: pick(HEALTHS, queryText('health')) ?? null,
    keyword: queryText('keyword'),
    sort: queryText('sort') === 'name' ? 'name' : 'lastAccessedAt',
    page: Math.max(1, Math.floor(Number(queryText('page'))) || 1),
    size: PAGE_SIZE,
  }
})

const activeCard = computed<Card | null>(
  () =>
    CARDS.find((card) =>
      CARD_QUERY_KEYS.every((key) => queryText(key) === (CARD_QUERY[card][key] ?? '')),
    ) ?? null,
)

/** 쿼리를 바꾸고 첫 페이지로 갑니다. 값이 비면 그 쿼리를 지웁니다. */
function updateQuery(changes: Record<string, string | undefined>) {
  const next: Record<string, string> = {}
  for (const [key, value] of Object.entries({ ...route.query, ...changes, page: undefined })) {
    if (typeof value === 'string' && value !== '') next[key] = value
  }
  return router.replace({ query: next })
}

function selectCard(card: Card) {
  updateQuery({
    status: undefined,
    inactive: undefined,
    health: undefined,
    stage: undefined,
    ...CARD_QUERY[card],
  })
}

function goToPage(page: number) {
  router.replace({ query: { ...route.query, page: String(page) } })
}

// 조회 영역의 조건은 고르는 동안 화면에만 두고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다.
// 카드를 누르거나 주소가 바뀌면 지금 걸린 조건으로 되돌립니다.
// 검색어는 서비스 이름과 담당자 이름·사번에서 찾습니다(OPS-01 keyword).
const draft = reactive({
  keyword: '',
  status: [] as string[],
  types: [] as string[],
  health: ALL as string,
  reviewing: ALL as string,
  sort: 'lastAccessedAt' as string,
})
function syncDraft(query: ServiceListQuery) {
  Object.assign(draft, {
    keyword: query.keyword,
    status: [...query.status],
    types: [...query.types],
    health: query.health ?? ALL,
    reviewing: query.reviewing ? REVIEWING : ALL,
    sort: query.sort,
  })
}
watch(listQuery, syncDraft, { immediate: true })

// 상태·타입은 여러 개 고를 수 있고, 목록 순서대로 쉼표로 이어 쿼리에 둡니다(OPS-01 status·type).
async function search() {
  const before = route.fullPath
  await updateQuery({
    keyword: draft.keyword.trim() || undefined,
    status: draft.status.join(',') || undefined,
    type: draft.types.join(',') || undefined,
    health: draft.health === ALL ? undefined : draft.health,
    reviewing: draft.reviewing === REVIEWING ? 'true' : undefined,
    sort: draft.sort === 'name' ? 'name' : undefined,
  })
  // 조건이 그대로면 주소가 바뀌지 않아 다시 부르지 않으므로, 검색을 누르면 직접 다시 불러옵니다.
  if (route.fullPath === before) await loadList()
}

/** 초기화 버튼: 조건을 모두 풀고 바로 다시 불러옵니다. 정렬은 필터가 아니라서 그대로 둡니다. */
async function resetFilter() {
  await router.replace({ query: route.query.sort ? { sort: route.query.sort } : {} })
  // 이미 조건이 없어 주소가 그대로여도, 조회 칸이 처음 값으로 돌아간 것을 걸린 조건에 맞춥니다.
  syncDraft(listQuery.value)
}

const summary = ref<OverviewSummary | null>(null)
const summaryError = ref<string | null>(null)
const items = ref<ServiceListItem[]>([])
/** 중단 카드의 정리 단계 표(LC-01) */
const cleanupItems = ref<CleanupItem[]>([])
const totalCount = ref(0)
const listError = ref<string | null>(null)
/** 목록을 처음 받기 전에만 스켈레톤을 보여 줍니다. 조건 변경 · 주기적 갱신 중에는 지난 목록을 그대로 둡니다. */
const listLoaded = ref(false)
const pageCount = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

/** 다음 단계 예정일 칸의 남은 일수 문구 */
function daysLeftText(daysLeft: number): string {
  if (daysLeft > 0) return `${daysLeft}일 남음`
  if (daysLeft === 0) return '오늘'
  return `${-daysLeft}일 지남`
}

function percent(value: number | null): string {
  return value === null ? '—' : `${value}%`
}

/** 환경 칸에 보일 그 환경의 요약. 배포가 없으면 빈 배열입니다. */
function envSummaries(row: ServiceListItem, env: Env) {
  return row.environments.filter((item) => item.env === env)
}

function openDetail(projectId: number) {
  router.push({ name: 'service-detail', params: { projectId } })
}

async function loadSummary() {
  try {
    summary.value = await getOverviewSummary()
    summaryError.value = null
  } catch (error) {
    summaryError.value = errorMessage(error)
  }
}

// 조건을 빠르게 바꿀 때 늦게 온 이전 응답이 목록을 덮지 않게 마지막 요청만 반영합니다.
let listSeq = 0

async function loadList() {
  const seq = ++listSeq
  const cleanupStage = stage.value
  try {
    if (cleanupStage) {
      const result = await getCleanupList({
        stage: cleanupStage,
        page: listQuery.value.page,
        size: PAGE_SIZE,
      })
      if (seq !== listSeq) return
      cleanupItems.value = result.items
      totalCount.value = result.totalCount
    } else {
      const query = listQuery.value
      const result = await getServiceList({
        ...query,
        types: query.types.flatMap((type) => TYPE_FILTER[type as keyof typeof TYPE_FILTER]),
      })
      if (seq !== listSeq) return
      items.value = result.items
      totalCount.value = result.totalCount
    }
    listError.value = null
  } catch (error) {
    if (seq !== listSeq) return
    // 이미 받은 목록이 있으면(주기적 갱신·조건 변경 중 일시 실패) 지난 목록과 개수를 그대로 두고 오류만 알립니다.
    if (!listLoaded.value) {
      items.value = []
      cleanupItems.value = []
      totalCount.value = 0
    }
    listError.value = errorMessage(error)
  } finally {
    if (seq === listSeq) listLoaded.value = true
  }
}

// 표가 바뀌면(서비스 목록 ↔ 정리 단계) 다른 표의 지난 행이 새 열 이름 아래 남지 않게 처음 받는 것처럼 다룹니다.
watch(stage, () => (listLoaded.value = false))
watch([listQuery, stage], loadList, { immediate: true })
loadSummary()
useIntervalFn(() => {
  loadSummary()
  loadList()
}, REFRESH_MS)

const STATUS_ITEMS = FILTER_STATUSES.map((status) => ({
  value: status,
  text: STATUS_INFO[status].label,
}))
const TYPE_ITEMS = APP_TYPES.map((type) => ({ value: type, text: TYPE_LABEL[type] }))
const HEALTH_ITEMS = [
  { value: ALL, text: '전체 헬스' },
  ...HEALTHS.map((health) => ({ value: health, text: HEALTH_INFO[health].label })),
]
const SORT_ITEMS = [
  { value: 'lastAccessedAt', text: '마지막 접속 오래된 순' },
  { value: 'name', text: '이름순' },
]
const REVIEWING_ITEMS = [
  { value: ALL, text: '전체' },
  { value: REVIEWING, text: '심사 중만' },
]

// 표 셀은 기본으로 아무 글자에서나 줄을 바꿔, 창이 좁으면 이름·CPU·메모리가 한 글자씩 끊깁니다.
// 모든 열을 줄바꿈하지 않게 두어 좁은 창에서는 표를 가로로 스크롤합니다.
// 샘플 그리드처럼 짧은 값(상태·날짜·담당자)은 가운데, 서비스명·유형·환경은 칸 왼쪽에 맞춥니다.
// 환경은 DEV · PROD 칸으로 나누고 머리글 위 칸 하나로 묶습니다.
const ENVS: readonly Env[] = ['DEV', 'PROD']
const ENV_GROUP = '환경별 헬스 · CPU · 메모리'
const SERVICE_COLUMNS: XTableColumn[] = [
  { key: 'name', label: '서비스명', nowrap: true },
  { key: 'type', label: '서비스 유형', nowrap: true },
  { key: 'status', label: '상태', align: 'center', nowrap: true },
  ...ENVS.map((env) => ({ key: env, label: env, group: ENV_GROUP, nowrap: true })),
  { key: 'lastAccessedAt', label: '마지막 접속', width: '128px', align: 'center', nowrap: true },
  { key: 'owner', label: '담당자', width: '240px', align: 'center', nowrap: true },
]

const cleanupColumns = computed<XTableColumn[]>(() => {
  const labels = stage.value ? STAGE_COLUMNS[stage.value] : { entered: '', next: '' }
  return [
    { key: 'name', label: '서비스명', nowrap: true },
    { key: 'type', label: '서비스 유형', nowrap: true },
    { key: 'owner', label: '담당자', width: '240px', align: 'center', nowrap: true },
    { key: 'enteredOn', label: labels.entered, align: 'center', nowrap: true },
    { key: 'nextStageOn', label: labels.next, align: 'center', nowrap: true },
    { key: 'operation', label: '작업', align: 'center', nowrap: true },
  ]
})

/** 표 행을 누르면 서비스 상세로 갑니다. 행 안의 링크는 표가 행 클릭으로 보지 않습니다. */
function onRowClick(row: { projectId: number }) {
  openDetail(row.projectId)
}
</script>

<template>
  <PageHeader title="운영 현황">
    <template #actions>
      <span v-if="summary" class="x-fc--secondary hp-fs--sm">
        30초마다 갱신 · {{ formatMonthDayTime(summary.checkedAt) }}
      </span>
    </template>
  </PageHeader>

  <p v-if="summaryError" class="x-fc--error" role="alert">{{ summaryError }}</p>

  <p
    v-if="summary && summary.lifecycleHalted?.halted !== false"
    class="x-fc--warning"
    role="status"
  >
    접속 수집 상태를 확인하지 못해 중단 예고·자동 중단을 보류하고 있습니다.
    <span v-if="summary?.lifecycleHalted?.gapDates?.length"
      >점검 필요일: {{ summary.lifecycleHalted.gapDates.join(', ') }}</span
    >
  </p>

  <KpiStrip v-if="summary">
    <KpiItem
      label="전체"
      :value="formatNumber(summary.total)"
      unit="개"
      selectable
      :active="activeCard === 'ALL'"
      @select="selectCard('ALL')"
    />
    <KpiItem
      label="가동"
      :value="formatNumber(summary.running.count + summary.inactive)"
      unit="개"
      :detail="`심사 중 ${formatNumber(summary.running.reviewing)}`"
      selectable
      :active="activeCard === 'RUNNING'"
      @select="selectCard('RUNNING')"
    />
    <KpiItem
      label="장애"
      :value="formatNumber(summary.unhealthy.count)"
      unit="개"
      :detail="`확인 불가 ${formatNumber(summary.unhealthy.unknown)}`"
      :value-class="summary.unhealthy.count > 0 ? 'x-fc--error' : undefined"
      selectable
      :active="activeCard === 'UNHEALTHY'"
      @select="selectCard('UNHEALTHY')"
    />
    <KpiItem
      label="중단"
      :value="formatNumber(summary.stopped.count)"
      unit="개"
      detail="90일 뒤 삭제"
      selectable
      :active="activeCard === 'STOPPED'"
      @select="selectCard('STOPPED')"
    />
  </KpiStrip>
  <LoadingRegion v-else-if="!summaryError" label="운영 현황을 불러오는 중">
    <SkeletonKpiStrip :count="4" />
  </LoadingRegion>

  <!-- 조건은 고르기만 하고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다. -->
  <x-filter-box
    v-if="!stage"
    class="ops-filters"
    :cols="6"
    search-text="검색"
    hide-reset
    @search="search"
  >
    <template #actions>
      <x-icon-button
        class="ops-filters__reset"
        shape="border"
        icon="refresh-cw-01"
        label="초기화"
        @click="resetFilter"
      />
    </template>
    <x-filter-item label="검색어">
      <x-text-field
        v-model="draft.keyword"
        aria-label="서비스·담당자 검색"
        placeholder="서비스 이름, 담당자"
      />
    </x-filter-item>
    <x-filter-item label="상태">
      <x-multi-dropdown
        v-model="draft.status"
        :items="STATUS_ITEMS"
        placeholder="전체 상태"
        aria-label="상태"
      />
    </x-filter-item>
    <x-filter-item label="앱 타입">
      <x-multi-dropdown
        v-model="draft.types"
        :items="TYPE_ITEMS"
        placeholder="전체 타입"
        aria-label="앱 타입"
      />
    </x-filter-item>
    <x-filter-item label="헬스">
      <x-dropdown v-model="draft.health" :items="HEALTH_ITEMS" aria-label="헬스" />
    </x-filter-item>
    <x-filter-item label="심사">
      <x-dropdown v-model="draft.reviewing" :items="REVIEWING_ITEMS" aria-label="심사" />
    </x-filter-item>
    <x-filter-item label="정렬">
      <x-dropdown v-model="draft.sort" :items="SORT_ITEMS" aria-label="정렬" />
    </x-filter-item>
  </x-filter-box>

  <SectionCard :title="stage === 'STOPPED' ? '중단된 서비스' : '서비스'">
    <x-box contents-gap="small">
      <x-action-bar :total="listLoaded && !listError ? totalCount : undefined" />

      <p v-if="listError" class="x-fc--error" role="alert">{{ listError }}</p>
      <span v-if="!listLoaded" role="status" class="sr-only">서비스 목록을 불러오는 중</span>

      <!-- 처음부터 불러오지 못했으면 빈 표 대신 오류만 보여 줍니다. -->
      <template v-if="!listError || (stage ? cleanupItems.length : items.length) > 0">
        <x-table
          v-if="!stage"
          :columns="SERVICE_COLUMNS"
          :rows="items"
          row-key="projectId"
          :loading="!listLoaded"
          grid
          clickable-rows
          :row-focusable="false"
          caption="서비스 목록"
          @row-click="onRowClick"
        >
          <template #cell-name="{ row }">
            <RouterLink
              :to="{ name: 'service-detail', params: { projectId: row.projectId } }"
              class="service-list__name"
            >
              {{ row.name }}
            </RouterLink>
          </template>
          <template #cell-type="{ row }">{{ TYPE_LABEL[row.type as AppType] }}</template>
          <template #cell-status="{ row }">
            <x-box auto-layout="row" justify="center" wrap contents-gap="xsmall">
              <StatusBadge :tone="STATUS_INFO[row.status as AppStatus].tone">
                {{ STATUS_INFO[row.status as AppStatus].label }}
              </StatusBadge>
              <StatusBadge v-if="row.reviewing" tone="challenge">심사 중</StatusBadge>
              <StatusBadge v-if="row.currentOperation" tone="info">
                {{ OPERATION_LABEL[row.currentOperation.operation as Operation] }} 진행 중
              </StatusBadge>
            </x-box>
          </template>
          <template v-for="env in ENVS" :key="env" #[`cell-${env}`]="{ row }">
            <x-box
              v-for="summary in envSummaries(row, env)"
              :key="summary.env"
              auto-layout="row"
              align="center"
              contents-gap="small"
            >
              <StatusBadge :tone="HEALTH_INFO[summary.health as Health].tone">
                {{ HEALTH_INFO[summary.health as Health].label }}
              </StatusBadge>
              <span v-if="row.type !== 'STATIC_WEBSITE'" class="x-fc--secondary hp-num">
                CPU {{ percent(summary.cpuPercent) }} · 메모리 {{ percent(summary.memoryPercent) }}
              </span>
            </x-box>
            <span v-if="envSummaries(row, env).length === 0" class="x-fc--secondary">
              배포 없음
            </span>
          </template>
          <template #cell-lastAccessedAt="{ row }">
            <span class="hp-num">
              {{ row.lastAccessedAt ? formatMonthDay(row.lastAccessedAt) : '접속 없음' }}
            </span>
          </template>
          <template #cell-owner="{ row }">
            <x-box auto-layout="row" align="center" justify="center" wrap contents-gap="xsmall">
              <span>{{ memberLabel(row.owner) }}</span>
              <StatusBadge v-if="row.owner.retired" tone="disabled">퇴사</StatusBadge>
            </x-box>
          </template>
          <template #empty> 조건에 맞는 서비스가 없습니다. </template>
        </x-table>

        <!-- 중단·비활성 카드: 정리 단계 표(기능 명세서 9.3.13) -->
        <x-table
          v-else
          :columns="cleanupColumns"
          :rows="cleanupItems"
          row-key="projectId"
          :loading="!listLoaded"
          grid
          clickable-rows
          :row-focusable="false"
          caption="정리 단계 서비스 목록"
          @row-click="onRowClick"
        >
          <template #cell-name="{ row }">
            <RouterLink
              :to="{ name: 'service-detail', params: { projectId: row.projectId } }"
              class="service-list__name"
            >
              {{ row.name }}
            </RouterLink>
          </template>
          <template #cell-type="{ row }">{{ TYPE_LABEL[row.type as AppType] }}</template>
          <template #cell-owner="{ row }">
            <x-box auto-layout="row" align="center" justify="center" wrap contents-gap="xsmall">
              <span>{{ row.owner.name }}</span>
              <StatusBadge v-if="row.owner.retired" tone="disabled">퇴사</StatusBadge>
            </x-box>
          </template>
          <template #cell-enteredOn="{ row }">
            <span class="hp-num">{{ row.enteredOn ? formatMonthDay(row.enteredOn) : '-' }}</span>
          </template>
          <template #cell-nextStageOn="{ row }">
            <span class="hp-num">
              <template v-if="row.nextStageOn && row.daysLeft !== null">
                {{ formatMonthDay(row.nextStageOn) }}
                <span
                  class="service-list__days-left"
                  :class="
                    row.daysLeft <= URGENT_DAYS ? 'hp-fw--medium x-fc--error' : 'x-fc--secondary'
                  "
                >
                  {{ daysLeftText(row.daysLeft) }}
                </span>
              </template>
              <template v-else>-</template>
            </span>
          </template>
          <template #cell-operation="{ row }">
            <x-box auto-layout="row" justify="center" wrap contents-gap="xsmall">
              <StatusBadge v-if="row.currentOperation" tone="info">
                {{ OPERATION_LABEL[row.currentOperation.operation as Operation] }} 진행 중
              </StatusBadge>
              <StatusBadge v-else-if="row.lastOperationFailed" tone="danger">실패</StatusBadge>
            </x-box>
          </template>
          <template #empty> 해당 단계의 서비스가 없습니다. </template>
        </x-table>
      </template>
    </x-box>

    <x-box auto-layout="row" justify="center">
      <ListPagination :page="listQuery.page" :page-count="pageCount" @change="goToPage" />
    </x-box>
  </SectionCard>
</template>

<style scoped>
.service-list__name {
  font-weight: 600;
}
.service-list__name:hover {
  text-decoration: underline;
}
.service-list__days-left {
  display: block;
}
</style>
