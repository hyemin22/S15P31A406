<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { LayoutDashboardIcon, SearchIcon } from '@lucide/vue'
import { listFavorites, type FavoriteProject } from '@/api/favorite'
import { ApiError } from '@/api/http'
import { appViewRoute } from '@/lib/appFrame'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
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
  <Dialog v-model:open="open">
    <DialogContent class="flex max-h-[85dvh] flex-col gap-4 text-body sm:max-w-md">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">즐겨찾기</DialogTitle>
        <DialogDescription class="text-caption">
          최근 30일 동안 많이 연 앱부터 보여 줍니다.
        </DialogDescription>
      </DialogHeader>
      <form role="search" class="relative" @submit.prevent="load()">
        <SearchIcon
          class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground"
          aria-hidden="true"
        />
        <Input
          v-model="keywordInput"
          type="search"
          aria-label="즐겨찾기 검색"
          placeholder="앱 이름, 주소로 검색"
          class="h-10 pl-9"
        />
      </form>
      <p v-if="loadError" role="alert" class="text-caption text-danger">{{ loadError }}</p>
      <SkeletonNavRows
        v-else-if="loading && !apps.length"
        :rows="5"
        label="즐겨찾기를 불러오는 중"
      />
      <p
        v-else-if="!apps.length"
        class="rounded-lg border px-4 py-6 text-center text-caption text-muted-foreground"
      >
        {{ keywordInput.trim() ? '찾는 앱이 없습니다.' : '즐겨찾기한 앱이 없습니다.' }}
      </p>
      <ul v-if="apps.length" class="-mx-1 flex min-h-0 flex-col gap-0.5 overflow-y-auto px-1">
        <li v-for="app in apps" :key="app.projectId">
          <RouterLink
            :to="appViewRoute(app.projectId, 'live')"
            class="flex min-h-10 min-w-0 items-center gap-2 rounded-lg px-3 py-2 hover:bg-muted"
            @click="close"
          >
            <LayoutDashboardIcon class="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
            <span class="min-w-0 flex-1 truncate" :title="app.name">{{ app.name }}</span>
            <span class="shrink-0 text-caption text-muted-foreground"
              >조회 {{ app.viewCount }}</span
            >
          </RouterLink>
        </li>
      </ul>
      <Button v-if="hasMore && !loadError" variant="outline" :disabled="loading" @click="load(true)"
        >더 보기</Button
      >
    </DialogContent>
  </Dialog>
</template>
