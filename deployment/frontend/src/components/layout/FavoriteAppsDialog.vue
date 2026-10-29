<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { listFavorites, type FavoriteProject } from '@/api/favorite'
import { ApiError } from '@/api/http'
import { appViewRoute } from '@/lib/appFrame'
import SkeletonNavRows from '@/components/common/skeleton/SkeletonNavRows.vue'

// 사이드바 「즐겨찾기 전체 보기」 창. 즐겨찾기한 운영 중인 앱을 조회수 순으로 보여 주고 이름 · 도메인으로 찾습니다(FAV-01).
const open = defineModel<boolean>('open', { required: true })

const PAGE_SIZE = 20
const keywordInput = ref('')
const apps = ref<FavoriteProject[]>([])
const totalCount = ref(0)
const page = ref(1)
const loading = ref(false)
const loadError = ref('')
let generation = 0
let searchTimer: ReturnType<typeof setTimeout> | undefined
const hasMore = computed(() => apps.value.length < totalCount.value)

async function load(append = false) {
  const version = ++generation
  loading.value = true
  loadError.value = ''
  const nextPage = append ? page.value + 1 : 1
  try {
    const result = await listFavorites({
      keyword: keywordInput.value,
      page: nextPage,
      size: PAGE_SIZE,
    })
    if (version !== generation) return
    apps.value = append ? [...apps.value, ...result.data] : result.data
    totalCount.value = result.totalCount
    page.value = nextPage
  } catch (error) {
    if (version !== generation) return
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '즐겨찾기를 불러오지 못했어요. 다시 시도해 주세요.'
  } finally {
    if (version === generation) loading.value = false
  }
}

// 입력을 멈추면 찾습니다. 빨리 입력해도 마지막 검색 결과만 보여 줍니다.
watch(keywordInput, () => {
  clearTimeout(searchTimer)
  if (open.value) searchTimer = setTimeout(() => void load(), 250)
})
// 닫을 때 검색어를 비워 다음에 열면 전체 목록부터 보여 줍니다.
watch(
  open,
  (value) => {
    clearTimeout(searchTimer)
    if (value) void load()
    else keywordInput.value = ''
  },
  { immediate: true },
)

function close() {
  open.value = false
}
</script>

<template>
  <x-modal v-model:open="open" title="즐겨찾기" size="small">
    <p class="favorite-apps__description">최근 30일 동안 많이 연 앱부터 보여 줍니다.</p>
    <form role="search" @submit.prevent="load()">
      <x-search-field
        v-model="keywordInput"
        aria-label="즐겨찾기 검색"
        placeholder="앱 이름, 주소로 검색"
        @search="load()"
      />
    </form>
    <p v-if="loadError" role="alert" class="favorite-apps__error">{{ loadError }}</p>
    <SkeletonNavRows
      v-else-if="loading && !apps.length"
      :rows="5"
      label="즐겨찾기를 불러오는 중"
    />
    <p v-else-if="!apps.length" class="favorite-apps__empty">
      {{ keywordInput.trim() ? '찾는 앱이 없습니다.' : '즐겨찾기한 앱이 없습니다.' }}
    </p>
    <ul v-if="apps.length" class="favorite-apps__list">
      <li v-for="app in apps" :key="app.projectId">
        <RouterLink
          :to="appViewRoute(app.projectId, 'live')"
          class="favorite-apps__item"
          @click="close"
        >
          <x-icon icon="layout-alt-01" class="favorite-apps__icon" />
          <span class="favorite-apps__name" :title="app.name">{{ app.name }}</span>
          <span class="favorite-apps__count">조회 {{ app.viewCount }}</span>
        </RouterLink>
      </li>
    </ul>
    <x-button
      v-if="hasMore && !loadError"
      text="더 보기"
      class="favorite-apps__more"
      :disabled="loading"
      @click="load(true)"
    />
  </x-modal>
</template>

<style scoped>
.favorite-apps__description {
  color: var(--x-color-fg-secondary);
}
.favorite-apps__error {
  color: var(--x-color-fg-error);
}
.favorite-apps__empty {
  padding: var(--x-spacing-xl) var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  color: var(--x-color-fg-secondary);
  text-align: center;
}
.favorite-apps__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-height: 0;
}
.favorite-apps__item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  min-height: 36px;
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border-radius: var(--x-radius-sm);
}
.favorite-apps__item:hover {
  background: var(--x-color-bg-hover);
}
.favorite-apps__item:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.favorite-apps__icon {
  color: var(--x-color-fg-neutral);
}
.favorite-apps__name {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.favorite-apps__count {
  flex: none;
  color: var(--x-color-fg-secondary);
  font-size: 12px;
}
.favorite-apps__more {
  align-self: stretch;
}
</style>

