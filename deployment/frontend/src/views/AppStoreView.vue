<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { appViewRoute } from '@/lib/appFrame'
import type { AppCategory, ProjectSort, ProjectSummary } from '@/api/project'
import { APP_CATEGORY_LABELS, listProjects } from '@/api/project'
import { ApiError } from '@/api/http'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCardGrid from '@/components/common/skeleton/SkeletonCardGrid.vue'
import AccessScopeBadge from '@/components/project/AccessScopeBadge.vue'
import AppInfoDialog from '@/components/project/AppInfoDialog.vue'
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
  <div class="app-store">
    <PageHeader title="앱 스토어" data-onboarding="store">
      <template #description>
        <p class="x-fc--secondary hp-fs--sm">사내에 공개된 앱을 찾아 바로 쓸 수 있습니다.</p>
      </template>
    </PageHeader>

    <x-page-contents gap="medium">
      <form
        class="app-store__search"
        data-onboarding="store-search"
        role="search"
        @submit.prevent="search"
      >
        <x-search-field
          v-model="keywordInput"
          aria-label="앱 검색"
          placeholder="앱 이름, 설명으로 검색"
          @search="search"
        />
      </form>

      <div class="app-store__filters">
        <div class="app-store__chips" role="group" aria-label="분류">
          <x-chip
            v-for="filter in CATEGORY_FILTERS"
            :key="filter.label"
            clickable
            :selected="category === filter.value"
            :text="filter.label"
            @click="selectCategory(filter.value)"
          />
        </div>
        <x-segment-button
          :model-value="sort"
          :items="SORTS"
          item-text="label"
          shape="borderless"
          label="정렬"
          @update:model-value="selectSort($event as ProjectSort)"
        />
      </div>
    </x-page-contents>

    <p v-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>

    <!-- 조건을 바꿔 다시 읽는 동안에는 지난 결과를 흐리게 남겨 둡니다. -->
    <div
      v-else-if="loaded"
      class="app-store__results"
      data-onboarding="store-results"
      :class="{ 'app-store__results--loading': loading }"
      :aria-busy="loading"
    >
      <x-action-bar>
        <template #left>
          <span class="x-fc--secondary">앱 {{ totalCount }}개</span>
        </template>
      </x-action-bar>
      <p v-if="apps.length === 0" class="app-store__empty x-fc--secondary">
        {{ keyword || category ? '조건에 맞는 앱이 없습니다.' : '아직 공개된 앱이 없습니다.' }}
      </p>
      <ul v-else class="app-store__grid">
        <li v-for="app in apps" :key="app.projectId">
          <x-card class="app-store__card">
            <AppThumbnail :url="app.thumbnailUrl" :name="app.name" />
            <div class="app-store__card-head">
              <span class="app-store__name hp-fw--bold">{{ app.name }}</span>
              <div class="app-store__card-meta">
                <x-badge color="neutral" size="small">{{
                  APP_CATEGORY_LABELS[app.category]
                }}</x-badge>
                <AccessScopeBadge :scope="app.accessScope ?? 'COMPANY_WIDE'" size="small" />
                <FavoriteToggle
                  :project-id="app.projectId"
                  :name="app.name"
                  :favorite="app.favorite"
                />
              </div>
            </div>
            <p class="app-store__description x-fc--secondary">
              {{ app.description || '설명이 없습니다.' }}
            </p>
            <div class="app-store__card-actions">
              <x-button size="small" @click="openDetail(app)">
                상세<span class="sr-only"> {{ app.name }}</span>
              </x-button>
              <x-button
                size="small"
                shape="solid"
                color="primary"
                :to="appViewRoute(app.projectId, 'live')"
              >
                열기<span class="sr-only"> {{ app.name }}</span>
              </x-button>
            </div>
          </x-card>
        </li>
      </ul>
      <div v-if="hasMore" class="app-store__more">
        <x-button text="더 보기" :disabled="loading" @click="load(true)" />
      </div>
    </div>

    <LoadingRegion v-else label="앱 목록을 불러오는 중">
      <x-skeleton width="56px" height="16px" />
      <SkeletonCardGrid :count="6" />
    </LoadingRegion>

    <AppInfoDialog v-model:open="detailOpen" :app="detailApp" />
  </div>
</template>

<style scoped>
.app-store,
.app-store__results {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.app-store__results {
  transition: opacity 0.15s;
}
.app-store__results--loading {
  opacity: 0.6;
}
.app-store__search {
  max-width: 480px;
}
.app-store__filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-md);
}
.app-store__chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm);
}
.app-store__empty {
  padding: var(--x-spacing-5xl) var(--x-spacing-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  text-align: center;
}
.app-store__grid {
  display: grid;
  gap: var(--x-spacing-lg);
}
.app-store__grid > li {
  display: flex;
}
.app-store__card {
  flex: 1;
  gap: var(--x-spacing-md);
}
.app-store__card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.app-store__name {
  min-width: 0;
  padding-top: var(--x-spacing-2xs);
}
.app-store__card-meta {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.app-store__description {
  display: -webkit-box;
  flex: 1;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
}
.app-store__card-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--x-spacing-sm);
}
.app-store__more {
  display: flex;
  justify-content: center;
}

@media (min-width: 640px) {
  .app-store__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (min-width: 1280px) {
  .app-store__grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
