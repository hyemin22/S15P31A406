<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { memberLabel } from '@/lib/member'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useIntervalFn } from '@vueuse/core'
import type { AppType, CleanupItem, Operation } from '@/api/lifecycle'
import { getCleanupList } from '@/api/lifecycle'
import type {
  AppStatus,
  Health,
  OverviewSummary,
  ServiceListItem,
  ServiceListQuery,
} from '@/api/service'
import { getOverviewSummary, getServiceList } from '@/api/service'
import { searchMembers, type MemberSearchItem } from '@/api/member'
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
  TYPE_LABEL,
} from '@/components/common/serviceLabels'

// 기능 명세서 9.1.1·9.1.2: 요약 카드와 목록은 30초마다 갱신하고, 필터·정렬·페이지는 URL 쿼리에 둡니다(code.md §3).
const REFRESH_MS = 30_000
const PAGE_SIZE = 20
// 공백일이 많으면 앞의 몇 개만 보여 주고 나머지는 개수로 줄입니다.
const GAP_DATES_SHOWN = 5
// 남은 일수가 이 값 이하면 강조합니다(기능 명세서 9.3.13).
const URGENT_DAYS = 3
// 드롭다운의 '전체' 항목은 별도 값으로 둡니다.
const ALL = 'ALL'

const APP_STATUSES: AppStatus[] = ['DEVELOPING', 'OPERATING', 'STOPPED', 'ARCHIVED', 'DISPOSED']
// 상태 필터에서 고를 수 있는 상태. 비활성(DISPOSED)은 비활성 카드의 정리 단계 표로 봅니다.
const FILTER_STATUSES: AppStatus[] = ['DEVELOPING', 'OPERATING', 'STOPPED', 'ARCHIVED']
const APP_TYPES: AppType[] = ['STATIC_WEBSITE', 'FE_ONLY', 'FE_BE', 'FE_BE_DB']
const HEALTHS: Health[] = ['HEALTHY', 'UNHEALTHY', 'STARTING', 'UNKNOWN', 'NOT_APPLICABLE']

// 카드를 누르면 거는 조건. 카드끼리 섞이지 않게 상태·헬스·정리 단계 쿼리만 씁니다(기능 명세서 9.1.1).
// 중단·비활성 카드는 정리 현황(LC-01)으로 단계 날짜와 함께 보여 줍니다(stage 쿼리). 미접속 단계는 화면에 보이지 않습니다.
type Card = 'ALL' | 'RUNNING' | 'UNHEALTHY' | 'STOPPED' | 'DISPOSED'
type CardQueryKey = 'status' | 'health' | 'stage'
const CARD_QUERY_KEYS: CardQueryKey[] = ['status', 'health', 'stage']
const CARD_QUERY: Record<Card, Partial<Record<CardQueryKey, string>>> = {
  ALL: {},
  RUNNING: { status: 'DEVELOPING,OPERATING' },
  UNHEALTHY: { health: 'UNHEALTHY' },
  STOPPED: { stage: 'STOPPED' },
  DISPOSED: { stage: 'DISPOSED' },
}
const CARDS: Card[] = ['ALL', 'RUNNING', 'UNHEALTHY', 'STOPPED', 'DISPOSED']

/** 정리 단계 표의 열 이름: 단계 진입일, 다음 단계 예정일 */
const STAGE_COLUMNS: Record<CleanupStageCard, { entered: string; next: string }> = {
  STOPPED: { entered: '중단일', next: '비활성 예정일' },
  DISPOSED: { entered: '비활성일', next: '백업 삭제일' },
}
type CleanupStageCard = 'STOPPED' | 'DISPOSED'
const CLEANUP_STAGES: CleanupStageCard[] = ['STOPPED', 'DISPOSED']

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

/** 중단·비활성 카드를 고르면 정리 단계 표를 보여 줍니다. */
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
    ownerId: Number(queryText('owner')) > 0 ? Math.floor(Number(queryText('owner'))) : null,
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
  router.replace({ query: next })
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

// 상태·타입은 여러 개 고를 수 있고, 목록 순서대로 쉼표로 이어 쿼리에 둡니다(OPS-01 status·type).
const statusFilter = computed({
  get: (): string[] => listQuery.value.status,
  set: (value: unknown[]) => updateQuery({ status: value.join(',') || undefined }),
})
const typeFilter = computed({
  get: (): string[] => listQuery.value.types,
  set: (value: unknown[]) => updateQuery({ type: value.join(',') || undefined }),
})
const healthFilter = computed({
  get: (): string => listQuery.value.health ?? ALL,
  set: (value: string) => updateQuery({ health: value === ALL ? undefined : value }),
})
const sort = computed({
  get: (): string => listQuery.value.sort,
  set: (value: string) => updateQuery({ sort: value === 'name' ? 'name' : undefined }),
})
const keyword = ref(listQuery.value.keyword)
watch(
  () => listQuery.value.keyword,
  (value) => (keyword.value = value),
)

function search() {
  updateQuery({ keyword: keyword.value.trim() || undefined })
}

function toggleReviewing() {
  updateQuery({ reviewing: listQuery.value.reviewing ? undefined : 'true' })
}

// 담당자 필터(owner 쿼리 = 회원 ID). 창에서 회원 검색(OPS-13)으로 찾아 고르면 바로 겁니다. 퇴사자는 검색에 나오지 않습니다.
const ownerDialogOpen = ref(false)
const ownerKeyword = ref('')
const ownerCandidates = ref<MemberSearchItem[] | null>(null)
const ownerSearching = ref(false)
const ownerSearchError = ref<string | null>(null)
/** 창에서 고른 담당자. 주소로 바로 들어오면 비어 있어 목록 행의 담당자에서 이름을 찾습니다. */
const pickedOwner = ref<MemberSearchItem | null>(null)

function setOwnerDialog(open: boolean) {
  ownerDialogOpen.value = open
  if (open) {
    ownerKeyword.value = ''
    ownerCandidates.value = null
    ownerSearchError.value = null
  }
}

async function searchOwners() {
  const keyword = ownerKeyword.value.trim()
  if (!keyword) {
    ownerSearchError.value = '이름·사번·부서·이메일을 입력하세요.'
    return
  }
  ownerSearching.value = true
  ownerSearchError.value = null
  try {
    ownerCandidates.value = await searchMembers(keyword)
  } catch (error) {
    ownerCandidates.value = null
    ownerSearchError.value = errorMessage(error)
  } finally {
    ownerSearching.value = false
  }
}

function pickOwner(member: MemberSearchItem) {
  pickedOwner.value = member
  ownerDialogOpen.value = false
  updateQuery({ owner: String(member.memberId) })
}

function clearOwner() {
  updateQuery({ owner: undefined })
}

const summary = ref<OverviewSummary | null>(null)
const summaryError = ref<string | null>(null)
const items = ref<ServiceListItem[]>([])
/** 중단·비활성 카드의 정리 단계 표(LC-01) */
const cleanupItems = ref<CleanupItem[]>([])
/** 비활성(폐기) 앱 수. 요약(OPS-09)은 비활성을 세지 않아 정리 현황에서 셉니다. 실패하면 null */
const disposedCount = ref<number | null>(null)
const totalCount = ref(0)
const listError = ref<string | null>(null)
/** 목록을 처음 받기 전에만 스켈레톤을 보여 줍니다. 조건 변경 · 주기적 갱신 중에는 지난 목록을 그대로 둡니다. */
const listLoaded = ref(false)
const pageCount = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

/** 걸린 담당자 칩의 글자. 고른 회원이나 목록 행의 담당자에서 이름을 찾고, 없으면 일반 문구를 씁니다. */
const ownerLabel = computed(() => {
  const ownerId = listQuery.value.ownerId
  if (ownerId === null) return null
  const owner =
    (pickedOwner.value?.memberId === ownerId ? pickedOwner.value : undefined) ??
    items.value.find((item) => item.owner.memberId === ownerId)?.owner
  return owner ? memberLabel(owner) : '고른 담당자'
})

const gapDatesText = computed(() => {
  const dates = summary.value?.lifecycleHalted.gapDates ?? []
  const shown = dates.slice(0, GAP_DATES_SHOWN).map(formatMonthDay).join(', ')
  return dates.length > GAP_DATES_SHOWN ? `${shown} 외 ${dates.length - GAP_DATES_SHOWN}일` : shown
})

/** 다음 단계 예정일 칸의 남은 일수 문구 */
function daysLeftText(daysLeft: number): string {
  if (daysLeft > 0) return `${daysLeft}일 남음`
  if (daysLeft === 0) return '오늘'
  return `${-daysLeft}일 지남`
}

function percent(value: number | null): string {
  return value === null ? '—' : `${value}%`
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

async function loadDisposedCount() {
  try {
    disposedCount.value = (await getCleanupList({ stage: 'DISPOSED', page: 1, size: 1 })).totalCount
  } catch {
    // 숫자 자리에 「-」를 둡니다. 목록을 고르면 표에 오류가 나옵니다.
    disposedCount.value = null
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
      const result = await getServiceList(listQuery.value)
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
loadDisposedCount()
useIntervalFn(() => {
  loadSummary()
  loadDisposedCount()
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

// 표 셀은 기본으로 아무 글자에서나 줄을 바꿔, 창이 좁으면 이름·CPU·메모리가 한 글자씩 끊깁니다.
// 모든 열을 줄바꿈하지 않게 두어 좁은 창에서는 표를 가로로 스크롤합니다.
const SERVICE_COLUMNS: XTableColumn[] = [
  { key: 'name', label: '서비스', nowrap: true },
  { key: 'status', label: '상태', nowrap: true },
  { key: 'environments', label: '환경별 헬스 · CPU · 메모리', nowrap: true },
  { key: 'lastAccessedAt', label: '마지막 접속', align: 'right', nowrap: true },
  { key: 'owner', label: '담당자', nowrap: true },
]

const cleanupColumns = computed<XTableColumn[]>(() => {
  const labels = stage.value ? STAGE_COLUMNS[stage.value] : { entered: '', next: '' }
  return [
    { key: 'name', label: '서비스', nowrap: true },
    { key: 'owner', label: '담당자', nowrap: true },
    { key: 'enteredOn', label: labels.entered, nowrap: true },
    { key: 'nextStageOn', label: labels.next, nowrap: true },
    { key: 'operation', label: '작업', nowrap: true },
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

  <p v-if="summary?.lifecycleHalted.halted" class="service-list__halted" role="status">
    <b>자동 정리 멈춤</b> · 최근 30일에 접속 기록이 없는 날이 있어 현업자 알림과 자동 중단을
    건너뛰고 있습니다. 공백일: {{ gapDatesText }}
  </p>
  <p v-if="summaryError" class="x-fc--error" role="alert">{{ summaryError }}</p>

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
      detail="30일 뒤 비활성"
      selectable
      :active="activeCard === 'STOPPED'"
      @select="selectCard('STOPPED')"
    />
    <KpiItem
      label="비활성"
      :value="disposedCount === null ? '-' : formatNumber(disposedCount)"
      unit="개"
      detail="백업 90일 보관"
      selectable
      :active="activeCard === 'DISPOSED'"
      @select="selectCard('DISPOSED')"
    />
  </KpiStrip>
  <LoadingRegion v-else-if="!summaryError" label="운영 현황을 불러오는 중">
    <SkeletonKpiStrip :count="5" />
  </LoadingRegion>

  <SectionCard
    :title="
      stage === 'STOPPED' ? '중단된 서비스' : stage === 'DISPOSED' ? '비활성 서비스' : '서비스'
    "
  >
    <!-- 상태·타입·헬스·정렬은 고르면 바로 다시 불러오고, 검색어는 검색 버튼(Enter)으로 겁니다. -->
    <x-filter-box
      v-if="!stage"
      class="service-list__filters"
      transparent
      :cols="5"
      search-text="검색"
      hide-reset
      @search="search"
    >
      <x-filter-item no-label>
        <x-text-field v-model="keyword" aria-label="서비스 이름 검색" />
      </x-filter-item>
      <x-filter-item no-label>
        <x-multi-dropdown
          v-model="statusFilter"
          :items="STATUS_ITEMS"
          placeholder="전체 상태"
          aria-label="상태"
        />
      </x-filter-item>
      <x-filter-item no-label>
        <x-multi-dropdown
          v-model="typeFilter"
          :items="TYPE_ITEMS"
          placeholder="전체 타입"
          aria-label="앱 타입"
        />
      </x-filter-item>
      <x-filter-item no-label>
        <x-dropdown v-model="healthFilter" :items="HEALTH_ITEMS" aria-label="헬스" />
      </x-filter-item>
      <x-filter-item no-label>
        <x-dropdown v-model="sort" :items="SORT_ITEMS" aria-label="정렬" />
      </x-filter-item>
    </x-filter-box>

    <x-box contents-gap="small">
      <x-action-bar :total="listLoaded && !listError ? totalCount : undefined">
        <template v-if="!stage">
          <x-chip
            v-if="ownerLabel"
            :text="`담당자 ${ownerLabel}`"
            remove-button
            @delete="clearOwner"
          />
          <x-button
            v-else
            size="small"
            icon="user-01"
            text="담당자 고르기"
            @click="setOwnerDialog(true)"
          />
          <x-button
            size="small"
            text="심사 중만"
            :color="listQuery.reviewing ? 'primary' : 'neutral'"
            :aria-pressed="listQuery.reviewing"
            @click="toggleReviewing"
          />
        </template>
      </x-action-bar>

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
          clickable-rows
          :row-focusable="false"
          caption="서비스 목록"
          @row-click="onRowClick"
        >
          <template #cell-name="{ row }">
            <x-box>
              <RouterLink
                :to="{ name: 'service-detail', params: { projectId: row.projectId } }"
                class="service-list__name"
              >
                {{ row.name }}
              </RouterLink>
              <span class="x-fc--secondary">{{ TYPE_LABEL[row.type as AppType] }}</span>
            </x-box>
          </template>
          <template #cell-status="{ row }">
            <x-box auto-layout="row" wrap contents-gap="xsmall">
              <StatusBadge :tone="STATUS_INFO[row.status as AppStatus].tone">
                {{ STATUS_INFO[row.status as AppStatus].label }}
              </StatusBadge>
              <StatusBadge v-if="row.reviewing" tone="warning">심사 중</StatusBadge>
              <StatusBadge v-if="row.currentOperation" tone="info">
                {{ OPERATION_LABEL[row.currentOperation.operation as Operation] }} 진행 중
              </StatusBadge>
            </x-box>
          </template>
          <template #cell-environments="{ row }">
            <x-box v-if="row.environments.length > 0" contents-gap="xsmall">
              <x-box
                v-for="env in row.environments"
                :key="env.env"
                auto-layout="row"
                align="center"
                contents-gap="small"
              >
                <span class="service-list__env">{{ env.env }}</span>
                <StatusBadge :tone="HEALTH_INFO[env.health as Health].tone">
                  {{ HEALTH_INFO[env.health as Health].label }}
                </StatusBadge>
                <span v-if="row.type !== 'STATIC_WEBSITE'" class="x-fc--secondary hp-num">
                  CPU {{ percent(env.cpuPercent) }} · 메모리 {{ percent(env.memoryPercent) }}
                </span>
              </x-box>
            </x-box>
            <span v-else class="x-fc--secondary">배포 없음</span>
          </template>
          <template #cell-lastAccessedAt="{ row }">
            <span class="hp-num">
              {{ row.lastAccessedAt ? formatMonthDay(row.lastAccessedAt) : '접속 없음' }}
            </span>
          </template>
          <template #cell-owner="{ row }">
            <x-box auto-layout="row" align="center" wrap contents-gap="xsmall">
              <span>{{ memberLabel(row.owner) }}</span>
              <StatusBadge v-if="row.owner.retired" tone="neutral">퇴사</StatusBadge>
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
          clickable-rows
          :row-focusable="false"
          caption="정리 단계 서비스 목록"
          @row-click="onRowClick"
        >
          <template #cell-name="{ row }">
            <x-box>
              <RouterLink
                :to="{ name: 'service-detail', params: { projectId: row.projectId } }"
                class="service-list__name"
              >
                {{ row.name }}
              </RouterLink>
              <span class="x-fc--secondary">{{ TYPE_LABEL[row.type as AppType] }}</span>
            </x-box>
          </template>
          <template #cell-owner="{ row }">
            <x-box auto-layout="row" align="center" wrap contents-gap="xsmall">
              <span>{{ row.owner.name }}</span>
              <StatusBadge v-if="row.owner.retired" tone="neutral">퇴사</StatusBadge>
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
            <x-box auto-layout="row" wrap contents-gap="xsmall">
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

    <x-box auto-layout="row" justify="end">
      <ListPagination :page="listQuery.page" :page-count="pageCount" @change="goToPage" />
    </x-box>
  </SectionCard>

  <x-modal :open="ownerDialogOpen" title="담당자 고르기" size="small" @update:open="setOwnerDialog">
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">고른 회원이 담당하는 서비스만 봅니다. 퇴사자는 나오지 않습니다.</p>
      <form class="owner-search" @submit.prevent="searchOwners">
        <x-text-field
          v-model="ownerKeyword"
          class="hp-grow"
          aria-label="담당자 검색어"
          placeholder="이름·사번·부서·이메일"
        />
        <x-button
          type="submit"
          :text="ownerSearching ? '찾는 중…' : '검색'"
          :disabled="ownerSearching"
        />
      </form>
      <p v-if="ownerSearchError" class="x-fc--error" role="alert">{{ ownerSearchError }}</p>
      <p v-else-if="ownerCandidates && ownerCandidates.length === 0" class="x-fc--secondary">
        찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
      </p>
      <ul v-else-if="ownerCandidates" class="owner-list" aria-label="담당자 후보">
        <li v-for="member in ownerCandidates" :key="member.memberId">
          <x-button class="hp-width--fil" :text="memberLabel(member)" @click="pickOwner(member)" />
        </li>
      </ul>
    </x-box>
    <template #action>
      <x-button text="닫기" @click="setOwnerDialog(false)" />
    </template>
  </x-modal>
</template>

<style scoped>
/* 조회 조건은 넓은 창에서 한 줄 5칸이고, 좁아지면 한 칸이 180px보다 작아지지 않게 여러 줄로 나눕니다. */
.service-list__filters :deep(.x-filter-box__items) {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
}
.service-list__halted {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-warning);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-warning-tint);
  color: var(--x-color-badge-warning-fg);
}
.service-list__name {
  font-weight: 600;
}
.service-list__name:hover {
  text-decoration: underline;
}
.service-list__env {
  width: 40px;
  flex: none;
}
.service-list__days-left {
  display: block;
}
.owner-search {
  display: flex;
  gap: var(--x-spacing-sm);
}
.owner-list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  max-height: 256px;
  overflow-y: auto;
}
</style>
