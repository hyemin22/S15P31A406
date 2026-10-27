<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { SearchIcon } from '@lucide/vue'
import { RouterLink } from 'vue-router'
import { appViewRoute } from '@/lib/appFrame'
import type { AppCategory, ProjectSort, ProjectSummary } from '@/api/project'
import { APP_CATEGORY_LABELS, listProjects } from '@/api/project'
import { ApiError } from '@/api/http'
import { formatDate } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import PageHeader from '@/components/common/PageHeader.vue'
import AppThumbnail from '@/components/project/AppThumbnail.vue'
import FavoriteToggle from '@/components/project/FavoriteToggle.vue'

const PAGE_SIZE = 24

const CATEGORY_FILTERS: { value: AppCategory | null; label: string }[] = [
  { value: null, label: '전체' },
  ...(Object.keys(APP_CATEGORY_LABELS) as AppCategory[]).map((value) => ({
    value,
    label: APP_CATEGORY_LABELS[value],
  })),
]

const SORTS: { value: ProjectSort; label: string }[] = [
  { value: 'NAME', label: '이름순' },
  { value: 'LATEST', label: '최신순' },
]

const keywordInput = ref('')
/** 검색 버튼을 누르거나 Enter로 확정한 검색어 */
const keyword = ref('')
const category = ref<AppCategory | null>(null)
const sort = ref<ProjectSort>('NAME')

const apps = ref<ProjectSummary[]>([])
const totalCount = ref(0)
const page = ref(1)
const loading = ref(false)
const loaded = ref(false)
const loadError = ref('')
// 조건을 빨리 바꾸면 늦게 온 이전 응답이 새 결과를 덮지 않게 합니다.
let generation = 0

/** 「상세」 창에 보여 줄 앱. 창을 닫아도 닫히는 동안 내용이 비지 않게 남겨 둡니다. */
const detailApp = ref<ProjectSummary | null>(null)
const detailOpen = ref(false)

function openDetail(app: ProjectSummary) {
  detailApp.value = app
  detailOpen.value = true
}

const hasMore = computed(() => apps.value.length < totalCount.value)

async function load(append = false) {
  const version = ++generation
  loading.value = true
  loadError.value = ''
  const nextPage = append ? page.value + 1 : 1
  try {
    // 앱 스토어는 공개되어 운영 중인 앱만 보여 줍니다.
    const result = await listProjects({
      keyword: keyword.value,
      category: category.value ?? undefined,
      status: ['OPERATING'],
      sort: sort.value,
      page: nextPage,
      size: PAGE_SIZE,
    })
    if (version !== generation) return
    apps.value = append ? [...apps.value, ...result.data] : result.data
    totalCount.value = result.totalCount
    page.value = nextPage
    loaded.value = true
  } catch (error) {
    if (version !== generation) return
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '앱 목록을 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    if (version === generation) loading.value = false
  }
}

function search() {
  keyword.value = keywordInput.value.trim()
  void load()
}

function selectCategory(value: AppCategory | null) {
  category.value = value
  void load()
}

function selectSort(value: ProjectSort) {
  sort.value = value
  void load()
}

onMounted(() => load())
</script>

<template>
  <PageHeader title="앱 스토어">
    <template #description>
      <p class="text-caption text-muted-foreground">사내에 공개된 앱을 찾아 바로 쓸 수 있습니다.</p>
    </template>
  </PageHeader>

  <div class="flex flex-col gap-4">
    <form class="flex gap-2" role="search" @submit.prevent="search">
      <div class="relative max-w-[480px] flex-1">
        <SearchIcon
          class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground"
          aria-hidden="true"
        />
        <Input
          v-model="keywordInput"
          type="search"
          aria-label="앱 검색"
          placeholder="앱 이름, 설명으로 검색"
          class="h-10 pl-9"
        />
      </div>
      <Button type="submit" variant="outline" class="h-10">검색</Button>
    </form>

    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="flex flex-wrap gap-2" role="group" aria-label="분류">
        <Button
          v-for="filter in CATEGORY_FILTERS"
          :key="filter.label"
          size="sm"
          :variant="category === filter.value ? 'default' : 'outline'"
          :aria-pressed="category === filter.value"
          class="rounded-full"
          @click="selectCategory(filter.value)"
        >
          {{ filter.label }}
        </Button>
      </div>
      <div class="flex gap-1" role="group" aria-label="정렬">
        <Button
          v-for="option in SORTS"
          :key="option.value"
          size="sm"
          variant="ghost"
          :aria-pressed="sort === option.value"
          :class="cn(sort === option.value ? 'font-bold text-foreground' : 'text-muted-foreground')"
          @click="selectSort(option.value)"
        >
          {{ option.label }}
        </Button>
      </div>
    </div>
  </div>

  <p v-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

  <template v-else-if="loaded">
    <p class="text-caption text-muted-foreground">앱 {{ totalCount }}개</p>
    <p
      v-if="apps.length === 0"
      class="rounded-xl border bg-card px-6 py-12 text-center text-muted-foreground"
    >
      {{ keyword || category ? '조건에 맞는 앱이 없습니다.' : '아직 공개된 앱이 없습니다.' }}
    </p>
    <ul v-else class="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">
      <li v-for="app in apps" :key="app.projectId">
        <article class="flex h-full flex-col gap-3 rounded-xl border bg-card p-5">
          <AppThumbnail :url="app.thumbnailUrl" :name="app.name" />
          <div class="flex items-start justify-between gap-2">
            <span class="min-w-0 font-bold">{{ app.name }}</span>
            <div class="-my-1 flex shrink-0 items-center gap-1">
              <span class="rounded-md bg-muted px-2 py-0.5 text-caption text-muted-foreground">
                {{ APP_CATEGORY_LABELS[app.category] }}
              </span>
              <FavoriteToggle
                :project-id="app.projectId"
                :name="app.name"
                :favorite="app.favorite"
              />
            </div>
          </div>
          <p class="line-clamp-2 flex-1 text-muted-foreground">
            {{ app.description || '설명이 없습니다.' }}
          </p>
          <div class="flex justify-end gap-2">
            <Button variant="outline" size="sm" @click="openDetail(app)">
              상세<span class="sr-only"> {{ app.name }}</span>
            </Button>
            <Button as-child size="sm">
              <RouterLink :to="appViewRoute(app.projectId, 'live')">
                열기<span class="sr-only"> {{ app.name }}</span>
              </RouterLink>
            </Button>
          </div>
        </article>
      </li>
    </ul>
    <div v-if="hasMore" class="flex justify-center">
      <Button variant="outline" :disabled="loading" @click="load(true)">더 보기</Button>
    </div>
  </template>

  <Dialog v-model:open="detailOpen">
    <DialogContent v-if="detailApp" class="max-h-[85dvh] overflow-y-auto text-body sm:max-w-md">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">{{ detailApp.name }}</DialogTitle>
        <DialogDescription class="text-caption">
          {{ APP_CATEGORY_LABELS[detailApp.category] }}
        </DialogDescription>
      </DialogHeader>
      <AppThumbnail :url="detailApp.thumbnailUrl" :name="detailApp.name" />
      <dl class="grid grid-cols-[136px_minmax(0,1fr)] gap-y-2 text-caption">
        <dt class="text-muted-foreground">설명</dt>
        <dd class="break-all whitespace-pre-line">
          {{ detailApp.description || '설명이 없습니다.' }}
        </dd>
        <dt class="text-muted-foreground">제작자</dt>
        <dd>{{ detailApp.owner.name }}</dd>
        <dt class="text-muted-foreground">마지막 업데이트 일자</dt>
        <dd>
          {{ detailApp.lastPublishedAt ? formatDate(detailApp.lastPublishedAt) : '기록 없음' }}
        </dd>
      </dl>
      <DialogFooter>
        <DialogClose as-child>
          <Button variant="outline">닫기</Button>
        </DialogClose>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
