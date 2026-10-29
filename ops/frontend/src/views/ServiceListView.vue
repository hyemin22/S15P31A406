<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useIntervalFn } from '@vueuse/core'
import type { AppType, CleanupItem } from '@/api/lifecycle'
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
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import ListPagination from '@/components/common/ListPagination.vue'
import KpiItem from '@/components/common/KpiItem.vue'
import KpiStrip from '@/components/common/KpiStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonKpiStrip from '@/components/common/skeleton/SkeletonKpiStrip.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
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
// reka-ui Select는 빈 문자열을 값으로 쓸 수 없어 '전체'를 별도 값으로 둡니다.
const ALL = 'ALL'

const APP_STATUSES: AppStatus[] = ['DEVELOPING', 'OPERATING', 'STOPPED', 'ARCHIVED', 'DISPOSED']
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

const typeFilter = computed({
  get: (): string => listQuery.value.types[0] ?? ALL,
  set: (value: string) => updateQuery({ type: value === ALL ? undefined : value }),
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
</script>

<template>
  <PageHeader title="운영 현황">
    <template #actions>
      <span v-if="summary" class="text-xs text-muted-foreground">
        30초마다 갱신 · {{ formatMonthDayTime(summary.checkedAt) }}
      </span>
    </template>
  </PageHeader>

  <p
    v-if="summary?.lifecycleHalted.halted"
    class="rounded-lg bg-warning-soft px-4 py-3 text-warning-soft-foreground"
    role="status"
  >
    <b>자동 정리 멈춤</b> · 최근 30일에 접속 기록이 없는 날이 있어 현업자 알림과 자동 중단을
    건너뛰고 있습니다. 공백일: {{ gapDatesText }}
  </p>
  <p v-if="summaryError" class="text-danger" role="alert">{{ summaryError }}</p>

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
      :value-class="summary.unhealthy.count > 0 ? 'text-danger' : undefined"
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
    body-class="p-0"
  >
    <template v-if="!stage" #actions>
      <div class="flex flex-wrap items-center gap-2">
        <form class="flex items-center gap-2" role="search" @submit.prevent="search">
          <Input v-model="keyword" class="h-9 w-48 bg-card" aria-label="서비스 이름 검색" />
          <Button type="submit" variant="secondary" size="sm">검색</Button>
        </form>
        <Select v-model="typeFilter">
          <SelectTrigger class="h-9 bg-card" aria-label="앱 타입">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem :value="ALL">전체 타입</SelectItem>
            <SelectItem v-for="type in APP_TYPES" :key="type" :value="type">
              {{ TYPE_LABEL[type] }}
            </SelectItem>
          </SelectContent>
        </Select>
        <Select v-model="healthFilter">
          <SelectTrigger class="h-9 bg-card" aria-label="헬스">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem :value="ALL">전체 헬스</SelectItem>
            <SelectItem v-for="health in HEALTHS" :key="health" :value="health">
              {{ HEALTH_INFO[health].label }}
            </SelectItem>
          </SelectContent>
        </Select>
        <Select v-model="sort">
          <SelectTrigger class="h-9 bg-card" aria-label="정렬">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem value="lastAccessedAt">마지막 접속 오래된 순</SelectItem>
            <SelectItem value="name">이름순</SelectItem>
          </SelectContent>
        </Select>
        <Button
          variant="secondary"
          size="sm"
          :aria-pressed="listQuery.reviewing"
          :class="listQuery.reviewing && 'ring-2 ring-brand'"
          @click="toggleReviewing"
        >
          심사 중만
        </Button>
      </div>
    </template>

    <p v-if="listError" class="px-6 pt-4 text-danger" role="alert">{{ listError }}</p>

    <Table v-if="!stage" :aria-busy="!listLoaded">
      <TableHeader>
        <TableRow>
          <TableHead>서비스</TableHead>
          <TableHead>상태</TableHead>
          <TableHead>환경별 헬스 · CPU · 메모리</TableHead>
          <TableHead class="text-right">마지막 접속</TableHead>
          <TableHead>담당자</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow
          v-for="item in items"
          :key="item.projectId"
          class="cursor-pointer"
          @click="openDetail(item.projectId)"
        >
          <TableCell>
            <div class="flex flex-col">
              <RouterLink
                :to="{ name: 'service-detail', params: { projectId: item.projectId } }"
                class="font-bold hover:underline"
                @click.stop
              >
                {{ item.name }}
              </RouterLink>
              <span class="text-caption text-muted-foreground">{{ TYPE_LABEL[item.type] }}</span>
            </div>
          </TableCell>
          <TableCell>
            <div class="flex flex-wrap gap-1.5">
              <StatusBadge :tone="STATUS_INFO[item.status].tone">
                {{ STATUS_INFO[item.status].label }}
              </StatusBadge>
              <StatusBadge v-if="item.reviewing" tone="warning">심사 중</StatusBadge>
              <StatusBadge v-if="item.currentOperation" tone="info">
                {{ OPERATION_LABEL[item.currentOperation.operation] }} 진행 중
              </StatusBadge>
            </div>
          </TableCell>
          <TableCell>
            <div v-if="item.environments.length > 0" class="flex flex-col gap-1">
              <div v-for="env in item.environments" :key="env.env" class="flex items-center gap-2">
                <span class="w-10 font-mono text-caption">{{ env.env }}</span>
                <StatusBadge :tone="HEALTH_INFO[env.health].tone">
                  {{ HEALTH_INFO[env.health].label }}
                </StatusBadge>
                <span
                  v-if="item.type !== 'STATIC_WEBSITE'"
                  class="text-caption text-muted-foreground tabular-nums"
                >
                  CPU {{ percent(env.cpuPercent) }} · 메모리 {{ percent(env.memoryPercent) }}
                </span>
              </div>
            </div>
            <span v-else class="text-caption text-muted-foreground">배포 없음</span>
          </TableCell>
          <TableCell class="text-right tabular-nums">
            {{ item.lastAccessedAt ? formatMonthDay(item.lastAccessedAt) : '접속 없음' }}
          </TableCell>
          <TableCell>
            <span>{{ item.owner.name }} · {{ item.owner.employeeNo }}</span>
            <StatusBadge v-if="item.owner.retired" tone="neutral" class="ml-1.5">퇴사</StatusBadge>
          </TableCell>
        </TableRow>
        <SkeletonTableRows v-if="!listLoaded" :columns="5" label="서비스 목록을 불러오는 중" />
        <TableEmpty v-else-if="items.length === 0 && !listError" :colspan="5">
          조건에 맞는 서비스가 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>

    <!-- 중단·비활성 카드: 정리 단계 표(기능 명세서 9.3.13) -->
    <Table v-else :aria-busy="!listLoaded">
      <TableHeader>
        <TableRow>
          <TableHead>서비스</TableHead>
          <TableHead>담당자</TableHead>
          <TableHead>{{ STAGE_COLUMNS[stage].entered }}</TableHead>
          <TableHead>{{ STAGE_COLUMNS[stage].next }}</TableHead>
          <TableHead>작업</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow
          v-for="item in cleanupItems"
          :key="item.projectId"
          class="cursor-pointer"
          @click="openDetail(item.projectId)"
        >
          <TableCell>
            <div class="flex flex-col">
              <RouterLink
                :to="{ name: 'service-detail', params: { projectId: item.projectId } }"
                class="font-bold hover:underline"
                @click.stop
              >
                {{ item.name }}
              </RouterLink>
              <span class="text-caption text-muted-foreground">{{ TYPE_LABEL[item.type] }}</span>
            </div>
          </TableCell>
          <TableCell>
            {{ item.owner.name }}
            <StatusBadge v-if="item.owner.retired" tone="neutral" class="ml-1.5">퇴사</StatusBadge>
          </TableCell>
          <TableCell class="tabular-nums">
            {{ item.enteredOn ? formatMonthDay(item.enteredOn) : '-' }}
          </TableCell>
          <TableCell class="tabular-nums">
            <template v-if="item.nextStageOn && item.daysLeft !== null">
              {{ formatMonthDay(item.nextStageOn) }}
              <div
                :class="
                  cn(
                    'text-caption',
                    item.daysLeft <= URGENT_DAYS
                      ? 'font-medium text-danger'
                      : 'text-muted-foreground',
                  )
                "
              >
                {{ daysLeftText(item.daysLeft) }}
              </div>
            </template>
            <template v-else>-</template>
          </TableCell>
          <TableCell>
            <div class="flex flex-wrap gap-1">
              <StatusBadge v-if="item.currentOperation" tone="info">
                {{ OPERATION_LABEL[item.currentOperation.operation] }} 진행 중
              </StatusBadge>
              <StatusBadge v-else-if="item.lastOperationFailed" tone="danger">실패</StatusBadge>
            </div>
          </TableCell>
        </TableRow>
        <SkeletonTableRows v-if="!listLoaded" :columns="5" label="서비스 목록을 불러오는 중" />
        <TableEmpty v-else-if="cleanupItems.length === 0 && !listError" :colspan="5">
          해당 단계의 서비스가 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>

    <ListPagination
      class="justify-end border-t px-6 py-3 text-caption"
      :page="listQuery.page"
      :page-count="pageCount"
      @change="goToPage"
    />
  </SectionCard>
</template>
