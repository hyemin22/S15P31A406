<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { errorMessage } from '@/api/client'
import {
  APP_CATEGORY_LABELS,
  APP_SORTS,
  APP_STAGES,
  getAdminApps,
  type AdminApp,
  type AppCategory,
  type AppSort,
  type AppStage,
} from '@/api/app'
import { portalPageUrl } from '@/auth/account'
import { formatDate, formatHourMinute, formatNumber } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import ListPagination from '@/components/common/ListPagination.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge, { type StatusTone } from '@/components/common/StatusBadge.vue'

// 배포 포털 「앱 관리」에서 옮긴 화면입니다(S15P31A406-306). 대시보드 요약과 같은 단계 이름을 씁니다.
const STAGE_LABEL: Record<AppStage, string> = {
  DEVELOPING: '만드는 중',
  PENDING_REVIEW: '승인 대기',
  OPERATING: '운영 중',
  STOPPED: '중지',
}
const STAGE_TONE: Record<AppStage, StatusTone> = {
  DEVELOPING: 'info',
  PENDING_REVIEW: 'warning',
  OPERATING: 'success',
  STOPPED: 'neutral',
}
const CATEGORIES = Object.keys(APP_CATEGORY_LABELS) as AppCategory[]
const SORT_LABEL: Record<AppSort, string> = { UPDATED: '최근 변경순', NAME: '이름순' }
const PAGE_SIZE = 10

const route = useRoute()
const router = useRouter()

function queryText(key: string): string {
  const value = route.query[key]
  return typeof value === 'string' ? value : ''
}

// 검색어·단계·분류·정렬·페이지는 새로고침·공유 후에도 남도록 라우트 쿼리에 둡니다(code.md §3).
const listQuery = computed(() => ({
  keyword: queryText('keyword'),
  stage: APP_STAGES.find((stage) => stage === queryText('stage')) ?? null,
  category: CATEGORIES.find((category) => category === queryText('category')) ?? null,
  sort: APP_SORTS.find((sort) => sort === queryText('sort')) ?? 'UPDATED',
  page: Math.max(1, Math.floor(Number(queryText('page'))) || 1),
  size: PAGE_SIZE,
}))
const filtered = computed(
  () =>
    listQuery.value.keyword !== '' ||
    listQuery.value.stage !== null ||
    listQuery.value.category !== null,
)

/** 쿼리를 바꾸고 첫 페이지로 갑니다. 값이 비면 그 쿼리를 지웁니다. */
function updateQuery(changes: Record<string, string | undefined>) {
  const next: Record<string, string> = {}
  for (const [key, value] of Object.entries({ ...route.query, ...changes, page: undefined })) {
    if (typeof value === 'string' && value !== '') next[key] = value
  }
  router.replace({ query: next })
}

function goToPage(page: number) {
  router.replace({ query: { ...route.query, page: String(page) } })
}

const keyword = ref(listQuery.value.keyword)
watch(
  () => listQuery.value.keyword,
  (value) => (keyword.value = value),
)

function search() {
  updateQuery({ keyword: keyword.value.trim() || undefined })
}

/** 정렬은 필터가 아니라서 초기화해도 그대로 둡니다. */
function resetFilter() {
  router.replace({ query: route.query.sort ? { sort: route.query.sort } : {} })
}

const apps = ref<AdminApp[]>([])
const totalCount = ref(0)
const loading = ref(false)
const listError = ref<string | null>(null)
const pageCount = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

// 조건을 빠르게 바꿀 때 늦게 온 이전 응답이 목록을 덮지 않게 마지막 요청만 반영합니다.
let listSeq = 0

async function loadList() {
  const seq = ++listSeq
  loading.value = true
  try {
    const result = await getAdminApps(listQuery.value)
    if (seq !== listSeq) return
    totalCount.value = result.totalCount
    listError.value = null
    // 보던 사이 앱이 지워져 마지막 페이지가 비면 남은 마지막 페이지로 옮깁니다.
    if (result.items.length === 0 && listQuery.value.page > pageCount.value) {
      goToPage(pageCount.value)
      return
    }
    apps.value = result.items
  } catch (error) {
    if (seq !== listSeq) return
    apps.value = []
    totalCount.value = 0
    listError.value = errorMessage(error)
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

watch(listQuery, loadList, { immediate: true })

function stageLabel(app: AdminApp): string {
  // 만드는 중이어도 확인용 배포를 마쳤으면 「확인용 배포 완료」로 보여 줍니다(배포 포털 대시보드와 같음).
  return app.stage === 'DEVELOPING' && app.devDeployed ? '확인용 배포 완료' : STAGE_LABEL[app.stage]
}

/** http · https 주소만 새 탭 링크로 엽니다. */
function webUrl(value: string | null): string | undefined {
  if (!value) return undefined
  try {
    return ['http:', 'https:'].includes(new URL(value).protocol) ? value : undefined
  } catch {
    return undefined
  }
}

// 수정 · 이관 · 삭제는 배포 포털의 앱 상세에서 합니다. 포털 주소가 없으면(로컬 npm run dev) 링크 없이 이름만 둡니다.
const rows = computed(() =>
  apps.value.map((app) => ({
    app,
    detailUrl: portalPageUrl(`/apps/${app.projectId}`) ?? undefined,
    repoHref: webUrl(app.repoWebUrl),
  })),
)

type AppRow = (typeof rows.value)[number]
const rowKey = (row: AppRow) => row.app.projectId

const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '앱 이름', width: '200px' },
  { key: 'stage', label: '단계', nowrap: true },
  { key: 'category', label: '분류', nowrap: true },
  { key: 'domain', label: '도메인', width: '176px' },
  { key: 'repo', label: '저장소' },
  { key: 'owner', label: '담당 현업자', nowrap: true },
  { key: 'updatedAt', label: '최근 변경', nowrap: true },
]
</script>

<template>
  <PageHeader title="앱 관리">
    <template #description>
      <p>
        담당 현업자와 상관없이 플랫폼의 모든 앱을 찾습니다. 수정 · 이관 · 삭제는 배포 포털의 앱
        상세에서 합니다.
      </p>
    </template>
    <template #actions>
      <x-button icon="refresh-cw-01" text="새로고침" :disabled="loading" @click="loadList" />
    </template>
  </PageHeader>

  <SectionCard title="앱">
    <x-filter-box transparent search-text="검색" hide-reset @search="search">
      <x-filter-item no-label>
        <x-text-field
          v-model="keyword"
          type="search"
          aria-label="앱 검색"
          placeholder="앱 이름, 도메인, 담당자"
          :maxlength="100"
        />
      </x-filter-item>
    </x-filter-box>

    <x-box contents-gap="small">
      <x-box auto-layout="row" align="center" justify="between" wrap contents-gap="small">
        <x-box role="group" aria-label="단계 필터" auto-layout="row" wrap contents-gap="xsmall">
          <x-button
            size="small"
            text="전체"
            :shape="listQuery.stage === null ? 'border' : 'borderless'"
            :color="listQuery.stage === null ? 'primary' : 'neutral'"
            :aria-pressed="listQuery.stage === null"
            @click="updateQuery({ stage: undefined })"
          />
          <x-button
            v-for="stage in APP_STAGES"
            :key="stage"
            size="small"
            :text="STAGE_LABEL[stage]"
            :shape="listQuery.stage === stage ? 'border' : 'borderless'"
            :color="listQuery.stage === stage ? 'primary' : 'neutral'"
            :aria-pressed="listQuery.stage === stage"
            @click="updateQuery({ stage })"
          />
        </x-box>
        <x-box role="group" aria-label="정렬" auto-layout="row" contents-gap="xsmall">
          <x-button
            v-for="sort in APP_SORTS"
            :key="sort"
            size="small"
            shape="borderless"
            :text="SORT_LABEL[sort]"
            :color="listQuery.sort === sort ? 'primary' : 'neutral'"
            :aria-pressed="listQuery.sort === sort"
            @click="updateQuery({ sort: sort === 'UPDATED' ? undefined : sort })"
          />
        </x-box>
      </x-box>
      <x-box role="group" aria-label="분류 필터" auto-layout="row" wrap contents-gap="xsmall">
        <x-button
          size="small"
          text="전체"
          :shape="listQuery.category === null ? 'border' : 'borderless'"
          :color="listQuery.category === null ? 'primary' : 'neutral'"
          :aria-pressed="listQuery.category === null"
          @click="updateQuery({ category: undefined })"
        />
        <x-button
          v-for="category in CATEGORIES"
          :key="category"
          size="small"
          :text="APP_CATEGORY_LABELS[category]"
          :shape="listQuery.category === category ? 'border' : 'borderless'"
          :color="listQuery.category === category ? 'primary' : 'neutral'"
          :aria-pressed="listQuery.category === category"
          @click="updateQuery({ category })"
        />
      </x-box>
    </x-box>

    <x-box contents-gap="small">
      <x-action-bar>
        <template #left>
          <span aria-live="polite" class="x-fc--secondary">
            <span v-if="loading">앱을 불러오는 중입니다</span>
            <span v-else-if="!listError">
              {{ filtered ? '검색 결과' : '전체 앱' }}
              <b class="hp-fw--bold x-fc--primary">{{ formatNumber(totalCount) }}개</b>
            </span>
          </span>
        </template>
        <x-button
          v-if="filtered"
          size="small"
          text="필터 초기화"
          trailing-icon="x-close"
          @click="resetFilter"
        />
      </x-action-bar>

      <p v-if="listError" class="x-fc--error" role="alert">{{ listError }}</p>

      <!-- 「앱을 불러오는 중입니다」를 위에서 이미 알리므로 로딩 행은 모양만 보여 줍니다. -->
      <x-table
        v-else
        :columns="COLUMNS"
        :rows="rows"
        :row-key="rowKey"
        :loading="loading && apps.length === 0"
        :class="{ 'app-table--stale': loading && apps.length > 0 }"
        caption="앱 목록"
      >
        <template #cell-name="{ row }">
          <a v-if="row.detailUrl" :href="row.detailUrl" class="app-table__name app-table__link">{{
            row.app.name
          }}</a>
          <span v-else class="app-table__name">{{ row.app.name }}</span>
        </template>
        <template #cell-stage="{ row }">
          <StatusBadge :tone="STAGE_TONE[row.app.stage as AppStage]">{{
            stageLabel(row.app)
          }}</StatusBadge>
        </template>
        <template #cell-category="{ row }">
          <x-badge size="small" :text="APP_CATEGORY_LABELS[row.app.category as AppCategory]" />
        </template>
        <template #cell-domain="{ row }">
          <span class="hp-truncate app-table__domain" :title="row.app.domain">{{
            row.app.domain
          }}</span>
        </template>
        <template #cell-repo="{ row }">
          <a
            v-if="row.app.repoUrl && row.repoHref"
            :href="row.repoHref"
            target="_blank"
            rel="noopener noreferrer"
            class="app-table__repo app-table__link x-fc--primary"
          >
            {{ row.app.repoUrl }}
            <x-icon icon="link-external-01" size="xs" />
            <span class="sr-only">(새 탭에서 열림)</span>
          </a>
          <template v-else-if="row.app.repoUrl">{{ row.app.repoUrl }}</template>
          <span v-else class="x-fc--secondary">연결 전</span>
        </template>
        <template #cell-owner="{ row }">{{ row.app.owner.name }}</template>
        <template #cell-updatedAt="{ row }">
          <span class="x-fc--secondary"
            >{{ formatDate(row.app.updatedAt) }} {{ formatHourMinute(row.app.updatedAt) }}</span
          >
        </template>
        <template #empty>
          {{
            filtered
              ? '조건에 맞는 앱이 없습니다. 검색어나 단계 · 분류 필터를 바꿔 보세요.'
              : '아직 등록된 앱이 없습니다.'
          }}
        </template>
      </x-table>
    </x-box>

    <x-box auto-layout="row" align="center" justify="between" wrap contents-gap="medium">
      <span class="x-fc--secondary">
        삭제된 앱은 보이지 않습니다. 중지 · 재시작 같은 서비스 운영은 운영 현황에서 합니다.
      </span>
      <ListPagination
        :page="listQuery.page"
        :page-count="pageCount"
        :disabled="loading"
        @change="goToPage"
      />
    </x-box>
  </SectionCard>
</template>

<style scoped>
.app-table--stale {
  opacity: var(--x-opacity-disabled);
}
.app-table__name {
  font-weight: 600;
}
.app-table__link:hover {
  text-decoration: underline;
}
.app-table__domain {
  display: block;
  max-width: 176px;
}
.app-table__repo {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
</style>
