<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { ChevronLeft, ChevronRight, LayoutGrid, LoaderCircle, Search, X } from '@lucide/vue'
import type { AdminProject, AdminProjectSort, AppCategory, AppStage } from '@/api/project'
import { APP_CATEGORY_LABELS, listAdminProjects } from '@/api/project'
import { ApiError } from '@/api/http'
import { cn } from '@/lib/utils'
import { formatHourMinute } from '@/lib/format'
import { FROM_ADMIN_APPS } from '@/components/layout/appOwnerView'
import ExternalLink from '@/components/common/ExternalLink.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import AppCategoryBadge from '@/components/project/AppCategoryBadge.vue'
import AppStageBadge from '@/components/project/AppStageBadge.vue'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'

const PAGE_SIZE = 10

// 대시보드 요약과 같은 단계 이름입니다. 만드는 중에는 확인용 배포를 마친 「확인용 배포 완료」도 들어갑니다.
const STAGE_FILTERS: { value: AppStage | null; label: string }[] = [
  { value: null, label: '전체' },
  { value: 'DEVELOPING', label: '만드는 중' },
  { value: 'PENDING_REVIEW', label: '승인 대기' },
  { value: 'OPERATING', label: '운영 중' },
  { value: 'STOPPED', label: '중지' },
]

const CATEGORY_FILTERS: { value: AppCategory | null; label: string }[] = [
  { value: null, label: '전체' },
  ...(Object.keys(APP_CATEGORY_LABELS) as AppCategory[]).map((value) => ({
    value,
    label: APP_CATEGORY_LABELS[value],
  })),
]

const SORTS: { value: AdminProjectSort; label: string }[] = [
  { value: 'UPDATED', label: '최근 변경순' },
  { value: 'NAME', label: '이름순' },
]

const keywordInput = ref('')
/** 검색 버튼을 누르거나 Enter로 확정한 검색어 */
const keyword = ref('')
const stage = ref<AppStage | null>(null)
const category = ref<AppCategory | null>(null)
const sort = ref<AdminProjectSort>('UPDATED')

const apps = ref<AdminProject[]>([])
const total = ref(0)
const page = ref(1)
const pages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const loading = ref(false)
const error = ref('')
const filtered = computed(() => !!keyword.value || !!stage.value || !!category.value)
// 조건을 빨리 바꾸면 늦게 온 이전 응답이 새 결과를 덮지 않게 합니다.
let generation = 0

/** 최근 변경 일시 'YYYY.MM.DD HH:mm'. 서버가 준 시각(+09:00)을 그대로 씁니다. */
function changedAt(isoDateTime: string) {
  return `${isoDateTime.slice(0, 10).replace(/-/g, '.')} ${formatHourMinute(isoDateTime)}`
}

async function load() {
  const version = ++generation
  loading.value = true
  error.value = ''
  try {
    const result = await listAdminProjects({
      keyword: keyword.value,
      stage: stage.value ?? undefined,
      category: category.value ?? undefined,
      sort: sort.value,
      page: page.value,
      size: PAGE_SIZE,
    })
    if (version !== generation) return
    total.value = result.totalCount
    // 보던 사이 앱이 지워져 마지막 페이지가 비면 남은 마지막 페이지를 다시 불러옵니다.
    if (page.value > pages.value) {
      page.value = pages.value
      await load()
      return
    }
    apps.value = result.data
  } catch (cause) {
    if (version !== generation) return
    apps.value = []
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '앱 목록을 불러오지 못했습니다. 연결을 확인하고 다시 시도해 주세요.'
  } finally {
    if (version === generation) loading.value = false
  }
}

function reload() {
  page.value = 1
  void load()
}

function search() {
  keyword.value = keywordInput.value.trim()
  reload()
}

function selectStage(value: AppStage | null) {
  stage.value = value
  reload()
}

function selectCategory(value: AppCategory | null) {
  category.value = value
  reload()
}

function selectSort(value: AdminProjectSort) {
  sort.value = value
  reload()
}

function reset() {
  keywordInput.value = ''
  keyword.value = ''
  stage.value = null
  category.value = null
  reload()
}

function movePage(next: number) {
  page.value = next
  void load()
}

onMounted(load)
onBeforeUnmount(() => {
  generation++
})
</script>

<template>
  <PageHeader title="앱 관리">
    <template #description>
      <p class="mt-1 text-caption text-muted-foreground">
        담당 현업자와 상관없이 플랫폼의 모든 앱을 찾습니다. 수정 · 이관 · 삭제는 앱 상세에서 합니다.
      </p>
    </template>
  </PageHeader>

  <section
    class="overflow-hidden rounded-xl border bg-card"
    aria-label="앱 목록"
    :aria-busy="loading"
  >
    <div class="flex flex-col gap-3 border-b p-5">
      <div class="flex flex-wrap items-center justify-between gap-4">
        <div class="flex flex-wrap gap-1" role="group" aria-label="단계 필터">
          <Button
            v-for="filter in STAGE_FILTERS"
            :key="filter.label"
            size="sm"
            :variant="stage === filter.value ? 'secondary' : 'ghost'"
            :aria-pressed="stage === filter.value"
            @click="selectStage(filter.value)"
            >{{ filter.label }}</Button
          >
        </div>
        <form class="flex w-full gap-2 sm:w-auto" role="search" @submit.prevent="search">
          <div class="relative min-w-0 flex-1">
            <Search
              class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground"
              aria-hidden="true"
            />
            <Input
              v-model="keywordInput"
              type="search"
              aria-label="앱 검색"
              placeholder="앱 이름, 도메인, 담당자로 검색"
              :maxlength="100"
              class="h-10 bg-background pl-9 sm:w-64"
            />
          </div>
          <Button type="submit" variant="outline">검색</Button>
        </form>
      </div>
      <div class="flex flex-wrap items-center justify-between gap-4">
        <div class="flex flex-wrap gap-1" role="group" aria-label="분류 필터">
          <Button
            v-for="filter in CATEGORY_FILTERS"
            :key="filter.label"
            size="sm"
            :variant="category === filter.value ? 'secondary' : 'ghost'"
            :aria-pressed="category === filter.value"
            @click="selectCategory(filter.value)"
            >{{ filter.label }}</Button
          >
        </div>
        <div class="flex gap-1" role="group" aria-label="정렬">
          <Button
            v-for="option in SORTS"
            :key="option.value"
            size="sm"
            variant="ghost"
            :aria-pressed="sort === option.value"
            :class="
              cn(sort === option.value ? 'font-bold text-foreground' : 'text-muted-foreground')
            "
            @click="selectSort(option.value)"
          >
            {{ option.label }}
          </Button>
        </div>
      </div>
    </div>

    <div
      class="flex items-center justify-between gap-3 px-5 py-3 text-caption text-muted-foreground"
      aria-live="polite"
    >
      <span v-if="loading" class="flex items-center gap-2"
        ><LoaderCircle class="size-3.5 animate-spin" aria-hidden="true" />앱을 불러오는
        중입니다</span
      >
      <span v-else-if="!error"
        >{{ filtered ? '검색 결과' : '전체 앱' }}
        <strong class="font-semibold text-foreground">{{ total.toLocaleString() }}개</strong></span
      >
      <span v-else>조회 실패</span>
      <Button v-if="filtered" variant="ghost" size="sm" @click="reset"
        >필터 초기화<X class="size-3"
      /></Button>
    </div>

    <div
      v-if="error"
      role="alert"
      class="flex flex-col items-center gap-4 border-t px-6 py-14 text-center"
    >
      <p class="max-w-lg text-sm text-destructive">{{ error }}</p>
      <Button variant="outline" @click="load">다시 불러오기</Button>
    </div>
    <div v-else-if="!loading && apps.length === 0" class="border-t px-6 py-16 text-center">
      <LayoutGrid class="mx-auto mb-4 size-9 text-muted-foreground" aria-hidden="true" />
      <h3 class="font-semibold">
        {{ filtered ? '조건에 맞는 앱이 없습니다' : '아직 등록된 앱이 없습니다' }}
      </h3>
      <p v-if="filtered" class="mt-2 text-sm text-muted-foreground">
        검색어나 단계 · 분류 필터를 바꿔 보세요.
      </p>
    </div>
    <Table v-else>
      <TableHeader>
        <TableRow class="bg-table-head hover:bg-table-head">
          <TableHead class="pl-5">앱 이름</TableHead>
          <TableHead>단계</TableHead>
          <TableHead>분류</TableHead>
          <TableHead>도메인</TableHead>
          <TableHead>저장소</TableHead>
          <TableHead>담당 현업자</TableHead>
          <TableHead class="pr-5">최근 변경</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody :class="{ 'opacity-50': loading }">
        <TableRow v-for="app in apps" :key="app.projectId">
          <TableCell class="min-w-56 py-4 pl-5">
            <RouterLink
              :to="{
                name: 'app-detail',
                params: { projectId: app.projectId },
                state: { from: FROM_ADMIN_APPS },
              }"
              class="font-semibold hover:underline"
              >{{ app.name }}</RouterLink
            >
          </TableCell>
          <TableCell
            ><AppStageBadge :stage="app.stage" :dev-deployed="app.devDeployed"
          /></TableCell>
          <TableCell><AppCategoryBadge :category="app.category" /></TableCell>
          <TableCell class="max-w-44"
            ><span class="block truncate text-caption" :title="app.domain">{{
              app.domain
            }}</span></TableCell
          >
          <TableCell class="whitespace-nowrap text-caption">
            <ExternalLink v-if="app.repoUrl" :href="app.repoWebUrl">{{ app.repoUrl }}</ExternalLink>
            <span v-else class="text-muted-foreground">연결 전</span>
          </TableCell>
          <TableCell class="whitespace-nowrap">{{ app.owner.name }}</TableCell>
          <TableCell class="pr-5 whitespace-nowrap text-caption text-muted-foreground">{{
            changedAt(app.updatedAt)
          }}</TableCell>
        </TableRow>
      </TableBody>
    </Table>
    <footer class="flex flex-wrap items-center justify-between gap-3 border-t px-5 py-4">
      <p class="text-xs text-muted-foreground">
        삭제된 앱은 보이지 않습니다. 중지 · 재시작 같은 서비스 운영은 운영 관리에서 합니다.
      </p>
      <nav class="flex items-center gap-3" aria-label="앱 목록 페이지">
        <Button
          variant="outline"
          size="icon-sm"
          :disabled="page <= 1 || loading || !!error"
          aria-label="이전 페이지"
          @click="movePage(page - 1)"
          ><ChevronLeft
        /></Button>
        <span class="text-caption tabular-nums">{{ page }} / {{ pages }}</span>
        <Button
          variant="outline"
          size="icon-sm"
          :disabled="page >= pages || loading || !!error"
          aria-label="다음 페이지"
          @click="movePage(page + 1)"
          ><ChevronRight
        /></Button>
      </nav>
    </footer>
  </section>
</template>
