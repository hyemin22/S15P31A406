<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ExternalLinkIcon, LayoutGridIcon, RefreshCwIcon, SearchIcon, XIcon } from '@lucide/vue'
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
import { cn } from '@/lib/utils'
import { Badge } from '@/components/ui/badge'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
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
</script>

<template>
  <PageHeader title="앱 관리">
    <template #description>
      <p class="text-caption text-muted-foreground">
        담당 현업자와 상관없이 플랫폼의 모든 앱을 찾습니다. 수정 · 이관 · 삭제는 배포 포털의 앱
        상세에서 합니다.
      </p>
    </template>
    <template #actions>
      <Button variant="secondary" :disabled="loading" @click="loadList">
        <RefreshCwIcon :class="cn(loading && 'animate-spin')" aria-hidden="true" />
        새로고침
      </Button>
    </template>
  </PageHeader>

  <SectionCard title="앱" body-class="p-0">
    <template #actions>
      <form class="flex items-center gap-2" role="search" @submit.prevent="search">
        <div class="relative">
          <SearchIcon
            class="pointer-events-none absolute top-2.5 left-3 size-4 text-muted-foreground"
            aria-hidden="true"
          />
          <Input
            v-model="keyword"
            type="search"
            class="h-9 w-56 bg-card pl-9"
            aria-label="앱 검색"
            placeholder="앱 이름, 도메인, 담당자"
            :maxlength="100"
          />
        </div>
        <Button type="submit" variant="secondary" size="sm">검색</Button>
      </form>
    </template>

    <div class="flex flex-col gap-3 border-b px-6 py-3">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex flex-wrap gap-1" role="group" aria-label="단계 필터">
          <Button
            size="sm"
            :variant="listQuery.stage === null ? 'secondary' : 'ghost'"
            :aria-pressed="listQuery.stage === null"
            @click="updateQuery({ stage: undefined })"
          >
            전체
          </Button>
          <Button
            v-for="stage in APP_STAGES"
            :key="stage"
            size="sm"
            :variant="listQuery.stage === stage ? 'secondary' : 'ghost'"
            :aria-pressed="listQuery.stage === stage"
            @click="updateQuery({ stage })"
          >
            {{ STAGE_LABEL[stage] }}
          </Button>
        </div>
        <div class="flex gap-1" role="group" aria-label="정렬">
          <Button
            v-for="sort in APP_SORTS"
            :key="sort"
            size="sm"
            variant="ghost"
            :aria-pressed="listQuery.sort === sort"
            :class="
              cn(listQuery.sort === sort ? 'font-bold text-foreground' : 'text-muted-foreground')
            "
            @click="updateQuery({ sort: sort === 'UPDATED' ? undefined : sort })"
          >
            {{ SORT_LABEL[sort] }}
          </Button>
        </div>
      </div>
      <div class="flex flex-wrap gap-1" role="group" aria-label="분류 필터">
        <Button
          size="sm"
          :variant="listQuery.category === null ? 'secondary' : 'ghost'"
          :aria-pressed="listQuery.category === null"
          @click="updateQuery({ category: undefined })"
        >
          전체
        </Button>
        <Button
          v-for="category in CATEGORIES"
          :key="category"
          size="sm"
          :variant="listQuery.category === category ? 'secondary' : 'ghost'"
          :aria-pressed="listQuery.category === category"
          @click="updateQuery({ category })"
        >
          {{ APP_CATEGORY_LABELS[category] }}
        </Button>
      </div>
    </div>

    <div
      class="flex items-center justify-between gap-3 px-6 py-3 text-caption text-muted-foreground"
      aria-live="polite"
    >
      <span v-if="loading">앱을 불러오는 중입니다</span>
      <span v-else-if="!listError">
        {{ filtered ? '검색 결과' : '전체 앱' }}
        <b class="font-semibold text-foreground">{{ formatNumber(totalCount) }}개</b>
      </span>
      <span v-else />
      <Button v-if="filtered" variant="ghost" size="sm" @click="resetFilter">
        필터 초기화
        <XIcon aria-hidden="true" />
      </Button>
    </div>

    <p v-if="listError" class="px-6 pb-4 text-danger" role="alert">{{ listError }}</p>

    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>앱 이름</TableHead>
          <TableHead>단계</TableHead>
          <TableHead>분류</TableHead>
          <TableHead>도메인</TableHead>
          <TableHead>저장소</TableHead>
          <TableHead>담당 현업자</TableHead>
          <TableHead>최근 변경</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody :class="cn(loading && 'opacity-50')">
        <TableRow v-for="{ app, detailUrl, repoHref } in rows" :key="app.projectId">
          <TableCell class="min-w-48 font-bold">
            <a v-if="detailUrl" :href="detailUrl" class="hover:underline">{{ app.name }}</a>
            <template v-else>{{ app.name }}</template>
          </TableCell>
          <TableCell>
            <StatusBadge :tone="STAGE_TONE[app.stage]">{{ stageLabel(app) }}</StatusBadge>
          </TableCell>
          <TableCell>
            <Badge variant="secondary">{{ APP_CATEGORY_LABELS[app.category] }}</Badge>
          </TableCell>
          <TableCell class="max-w-44">
            <span class="block truncate text-caption" :title="app.domain">{{ app.domain }}</span>
          </TableCell>
          <TableCell class="text-caption">
            <a
              v-if="app.repoUrl && repoHref"
              :href="repoHref"
              target="_blank"
              rel="noopener noreferrer"
              class="inline-flex items-center gap-1 text-primary hover:underline"
            >
              {{ app.repoUrl }}
              <ExternalLinkIcon class="size-3.5 shrink-0" aria-hidden="true" />
              <span class="sr-only">(새 탭에서 열림)</span>
            </a>
            <template v-else-if="app.repoUrl">{{ app.repoUrl }}</template>
            <span v-else class="text-muted-foreground">연결 전</span>
          </TableCell>
          <TableCell>{{ app.owner.name }}</TableCell>
          <TableCell class="text-caption text-muted-foreground">
            {{ formatDate(app.updatedAt) }} {{ formatHourMinute(app.updatedAt) }}
          </TableCell>
        </TableRow>
        <!-- 「앱을 불러오는 중입니다」를 위에서 이미 알리므로 스켈레톤은 모양만 보여 줍니다. -->
        <SkeletonTableRows
          v-if="loading && !listError && apps.length === 0"
          :columns="7"
          label=""
        />
        <TableEmpty v-else-if="!loading && !listError && apps.length === 0" :colspan="7">
          <span class="flex flex-col items-center gap-2">
            <LayoutGridIcon class="size-8 text-muted-foreground" aria-hidden="true" />
            {{
              filtered
                ? '조건에 맞는 앱이 없습니다. 검색어나 단계 · 분류 필터를 바꿔 보세요.'
                : '아직 등록된 앱이 없습니다.'
            }}
          </span>
        </TableEmpty>
      </TableBody>
    </Table>
    <div class="flex flex-wrap items-center justify-between gap-3 border-t px-6 py-3 text-caption">
      <span class="text-muted-foreground">
        삭제된 앱은 보이지 않습니다. 중지 · 재시작 같은 서비스 운영은 운영 현황에서 합니다.
      </span>
      <div v-if="pageCount > 1 || listQuery.page > 1" class="flex items-center gap-2">
        <Button
          variant="secondary"
          size="sm"
          :disabled="listQuery.page <= 1 || loading"
          @click="goToPage(listQuery.page - 1)"
        >
          이전
        </Button>
        <span class="tabular-nums">{{ listQuery.page }} / {{ pageCount }}</span>
        <Button
          variant="secondary"
          size="sm"
          :disabled="listQuery.page >= pageCount || loading"
          @click="goToPage(listQuery.page + 1)"
        >
          다음
        </Button>
      </div>
    </div>
  </SectionCard>
</template>
