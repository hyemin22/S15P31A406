<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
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
  PENDING_REVIEW: 'challenge',
  OPERATING: 'success',
  STOPPED: 'disabled',
}
const CATEGORIES = Object.keys(APP_CATEGORY_LABELS) as AppCategory[]
const SORT_LABEL: Record<AppSort, string> = { UPDATED: '최근 변경순', NAME: '이름순' }
const PAGE_SIZE = 10
const ALL = 'ALL'
const STAGE_ITEMS = [
  { value: ALL, text: '전체 단계' },
  ...APP_STAGES.map((stage) => ({ value: stage, text: STAGE_LABEL[stage] })),
]
const CATEGORY_ITEMS = [
  { value: ALL, text: '전체 분류' },
  ...CATEGORIES.map((category) => ({ value: category, text: APP_CATEGORY_LABELS[category] })),
]
const SORT_ITEMS = APP_SORTS.map((sort) => ({ value: sort, text: SORT_LABEL[sort] }))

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
  return router.replace({ query: next })
}

function goToPage(page: number) {
  router.replace({ query: { ...route.query, page: String(page) } })
}

// 조회 영역의 조건은 고르는 동안 화면에만 두고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다.
// 주소가 바뀌면 지금 걸린 조건으로 되돌립니다.
const draft = reactive({
  keyword: '',
  stage: ALL as string,
  category: ALL as string,
  sort: 'UPDATED' as string,
})
function syncDraft(query: typeof listQuery.value) {
  Object.assign(draft, {
    keyword: query.keyword,
    stage: query.stage ?? ALL,
    category: query.category ?? ALL,
    sort: query.sort,
  })
}
watch(listQuery, syncDraft, { immediate: true })

async function search() {
  const before = route.fullPath
  await updateQuery({
    keyword: draft.keyword.trim() || undefined,
    stage: draft.stage === ALL ? undefined : draft.stage,
    category: draft.category === ALL ? undefined : draft.category,
    sort: draft.sort === 'UPDATED' ? undefined : draft.sort,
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
  { key: 'stage', label: '단계', align: 'center', nowrap: true },
  { key: 'category', label: '분류', align: 'center', nowrap: true },
  { key: 'domain', label: '도메인', width: '176px' },
  { key: 'repo', label: '저장소' },
  { key: 'owner', label: '담당 현업자', width: '160px', align: 'center', nowrap: true },
  { key: 'updatedAt', label: '최근 변경', align: 'center', nowrap: true },
]
</script>

<template>
  <PageHeader title="앱 관리" />

  <!-- 조건은 고르기만 하고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다. -->
  <x-filter-box class="ops-filters" :cols="4" search-text="검색" hide-reset @search="search">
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
        type="search"
        aria-label="앱 검색"
        placeholder="앱 이름, 도메인, 담당자"
        :maxlength="100"
      />
    </x-filter-item>
    <x-filter-item label="단계">
      <x-dropdown v-model="draft.stage" :items="STAGE_ITEMS" aria-label="단계" />
    </x-filter-item>
    <x-filter-item label="분류">
      <x-dropdown v-model="draft.category" :items="CATEGORY_ITEMS" aria-label="분류" />
    </x-filter-item>
    <x-filter-item label="정렬">
      <x-dropdown v-model="draft.sort" :items="SORT_ITEMS" aria-label="정렬" />
    </x-filter-item>
  </x-filter-box>

  <SectionCard title="앱">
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
        grid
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

    <x-box auto-layout="row" justify="center">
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
