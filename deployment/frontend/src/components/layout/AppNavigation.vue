<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { HistoryIcon, LayoutDashboardIcon, StarIcon } from '@lucide/vue'
import { getSession } from '@/auth/runtime'
import { appViewRoute, type AppEnvironment } from '@/lib/appFrame'
import { SIDEBAR_FAVORITE_LIMIT, useFavorites } from '@/lib/favorites'
import { useRecentApps } from '@/lib/recentApps'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import SkeletonNavRows from '@/components/common/skeleton/SkeletonNavRows.vue'
import FavoriteAppsDialog from './FavoriteAppsDialog.vue'

// 사이드바 맨 끝의 「즐겨찾기」(서버, 조회수 순 5개 + 전체 보기 창)와 「최근 방문」(이 브라우저, 최근 5개).
// md 이상은 사이드바에 펼쳐 보이고, md 미만(주 메뉴가 가로 한 줄)은 아이콘 메뉴 항목 두 개만 두고 누르면 서브 메뉴로 엽니다.
const route = useRoute()
const session = getSession()
const { favorites, totalCount, loading, failed, refreshFavorites, setFavoriteOwner } =
  useFavorites()
const { recentApps, loadRecentApps, onStorage } = useRecentApps()
const allOpen = ref(false)
const memberId = computed(() => session.info.value?.memberId ?? null)
const hasMore = computed(() => totalCount.value > SIDEBAR_FAVORITE_LIMIT)
let loadedAt = 0

/** 지금 보고 있는 앱 보기(앱 ID와 환경). 앱 보기 화면이 아니면 null입니다. */
const current = computed(() =>
  route.name === 'app-viewer'
    ? {
        projectId: Number(route.params.projectId),
        environment: route.query.environment === 'preview' ? 'preview' : 'live',
      }
    : null,
)
function isCurrent(projectId: number, environment: AppEnvironment) {
  return current.value?.projectId === projectId && current.value.environment === environment
}

// 별표를 누르면 그 자리에서 다시 받으므로, 화면을 옮길 때는 다른 탭 · AI 도구에서 바꾼 것만 15초에 한 번 맞춥니다.
function refresh(force = false) {
  if (!force && Date.now() - loadedAt < 15_000) return
  loadedAt = Date.now()
  void refreshFavorites()
}

function openAll() {
  // 서브 메뉴가 닫히며 포커스를 돌려준 뒤에 창을 엽니다.
  setTimeout(() => (allOpen.value = true))
}

onMounted(() => window.addEventListener('storage', onStorage))
onBeforeUnmount(() => window.removeEventListener('storage', onStorage))
watch(
  memberId,
  (id) => {
    setFavoriteOwner(id)
    loadRecentApps(id)
    if (id) refresh(true)
  },
  { immediate: true },
)
watch(
  () => route.fullPath,
  () => refresh(),
)

// 펼친 앱 항목은 주 메뉴 항목(AppLayout)과 같은 높이 · 글자 · 아이콘 크기와 현재 위치 강조를 씁니다.
const linkClass = (active: boolean) =>
  cn(
    'relative flex h-11 min-w-0 items-center gap-2 rounded-lg px-3 font-medium text-sidebar-foreground hover:bg-muted',
    active &&
      'bg-sidebar-accent font-bold text-sidebar-accent-foreground hover:bg-sidebar-accent before:absolute before:top-2 before:bottom-2 before:-left-3 before:w-[3px] before:rounded-r-[3px] before:bg-sidebar-primary',
  )
const iconClass = (active: boolean) =>
  cn('size-5 shrink-0', active ? 'text-sidebar-accent-foreground' : 'text-muted-foreground')
// md 미만 가로 메뉴에만 보이며, 주 메뉴 항목처럼 아이콘만 보입니다(글자는 sr-only, 이름은 title 툴팁).
const menuTriggerClass =
  'flex h-11 w-11 flex-none items-center justify-center rounded-lg text-sidebar-foreground hover:bg-muted data-[state=open]:bg-muted md:hidden'
</script>

<template>
  <!-- md 이상: 사이드바에 펼쳐 둡니다. -->
  <section aria-labelledby="nav-favorites-title" class="mt-3 hidden border-t pt-2 md:block">
    <div class="flex items-center justify-between gap-2 px-3 pt-2 pb-1">
      <h2 id="nav-favorites-title" class="text-xs leading-[18px] font-medium text-muted-foreground">
        즐겨찾기
      </h2>
      <Button
        v-if="hasMore"
        variant="link"
        size="sm"
        class="h-auto px-0 text-xs"
        @click="allOpen = true"
        >전체 보기<span class="sr-only"> 즐겨찾기 {{ totalCount }}개</span></Button
      >
    </div>
    <SkeletonNavRows v-if="loading && !favorites.length" label="즐겨찾기를 불러오는 중" />
    <div class="flex flex-col gap-0.5">
      <RouterLink
        v-for="app in favorites"
        :key="app.projectId"
        :to="appViewRoute(app.projectId, 'live')"
        :aria-current="isCurrent(app.projectId, 'live') ? 'page' : undefined"
        :class="linkClass(isCurrent(app.projectId, 'live'))"
      >
        <LayoutDashboardIcon :class="iconClass(isCurrent(app.projectId, 'live'))" aria-hidden="true" />
        <span class="min-w-0 flex-1 truncate" :title="app.name">{{ app.name }}</span>
      </RouterLink>
    </div>
    <p
      v-if="!loading && !failed && !favorites.length"
      class="px-3 py-2 text-caption text-muted-foreground"
    >
      앱 스토어에서 별표를 눌러 더해 보세요.
    </p>
    <div v-if="failed" class="px-3 py-2 text-caption text-muted-foreground">
      <p>즐겨찾기를 불러오지 못했어요.</p>
      <Button variant="link" size="sm" class="h-auto px-0 text-caption" @click="refresh(true)"
        >다시 불러오기</Button
      >
    </div>
  </section>

  <section aria-labelledby="nav-recent-title" class="mt-1 hidden md:block">
    <h2
      id="nav-recent-title"
      class="px-3 pt-2 pb-1 text-xs leading-[18px] font-medium text-muted-foreground"
    >
      최근 방문
    </h2>
    <div class="flex flex-col gap-0.5">
      <RouterLink
        v-for="app in recentApps"
        :key="`${app.projectId}:${app.environment}`"
        :to="appViewRoute(app.projectId, app.environment)"
        :aria-current="isCurrent(app.projectId, app.environment) ? 'page' : undefined"
        :class="linkClass(isCurrent(app.projectId, app.environment))"
      >
        <LayoutDashboardIcon
          :class="iconClass(isCurrent(app.projectId, app.environment))"
          aria-hidden="true"
        />
        <span class="min-w-0 flex-1 truncate" :title="app.name">{{ app.name }}</span>
        <span
          v-if="app.environment === 'preview'"
          class="shrink-0 rounded bg-warning-soft px-1.5 py-0.5 text-[11px] text-warning-soft-foreground"
          >확인용</span
        >
      </RouterLink>
    </div>
    <p v-if="!recentApps.length" class="px-3 py-2 text-caption text-muted-foreground">
      최근에 연 앱이 없습니다.
    </p>
  </section>

  <!-- md 미만: 가로 메뉴 끝에 두 메뉴만 두고, 누르면 목록을 서브 메뉴로 엽니다. -->
  <DropdownMenu>
    <DropdownMenuTrigger title="즐겨찾기" :class="menuTriggerClass">
      <StarIcon class="size-5 text-muted-foreground" aria-hidden="true" />
      <span class="sr-only">즐겨찾기</span>
    </DropdownMenuTrigger>
    <DropdownMenuContent class="w-64 max-w-[calc(100vw-1rem)]" aria-label="즐겨찾기">
      <DropdownMenuItem
        v-for="app in favorites"
        :key="app.projectId"
        as-child
        class="min-h-10 text-body"
      >
        <RouterLink
          :to="appViewRoute(app.projectId, 'live')"
          :aria-current="isCurrent(app.projectId, 'live') ? 'page' : undefined"
        >
          <LayoutDashboardIcon aria-hidden="true" />
          <span class="min-w-0 flex-1 truncate">{{ app.name }}</span>
        </RouterLink>
      </DropdownMenuItem>
      <DropdownMenuItem v-if="failed" class="min-h-10 text-body" @select="refresh(true)">
        즐겨찾기를 불러오지 못했어요. 다시 불러오기
      </DropdownMenuItem>
      <DropdownMenuItem
        v-else-if="!favorites.length"
        disabled
        class="min-h-10 text-caption text-muted-foreground"
      >
        {{ loading ? '불러오는 중…' : '앱 스토어에서 별표를 눌러 더해 보세요.' }}
      </DropdownMenuItem>
      <template v-if="hasMore">
        <DropdownMenuSeparator />
        <DropdownMenuItem class="min-h-10 text-body" @select="openAll">
          전체 보기<span class="sr-only"> 즐겨찾기 {{ totalCount }}개</span>
        </DropdownMenuItem>
      </template>
    </DropdownMenuContent>
  </DropdownMenu>

  <DropdownMenu>
    <DropdownMenuTrigger title="최근 방문" :class="menuTriggerClass">
      <HistoryIcon class="size-5 text-muted-foreground" aria-hidden="true" />
      <span class="sr-only">최근 방문</span>
    </DropdownMenuTrigger>
    <DropdownMenuContent class="w-64 max-w-[calc(100vw-1rem)]" aria-label="최근 방문">
      <DropdownMenuItem
        v-for="app in recentApps"
        :key="`${app.projectId}:${app.environment}`"
        as-child
        class="min-h-10 text-body"
      >
        <RouterLink
          :to="appViewRoute(app.projectId, app.environment)"
          :aria-current="isCurrent(app.projectId, app.environment) ? 'page' : undefined"
        >
          <LayoutDashboardIcon aria-hidden="true" />
          <span class="min-w-0 flex-1 truncate">{{ app.name }}</span>
          <span
            v-if="app.environment === 'preview'"
            class="shrink-0 rounded bg-warning-soft px-1.5 py-0.5 text-[11px] text-warning-soft-foreground"
            >확인용</span
          >
        </RouterLink>
      </DropdownMenuItem>
      <DropdownMenuItem
        v-if="!recentApps.length"
        disabled
        class="min-h-10 text-caption text-muted-foreground"
      >
        최근에 연 앱이 없습니다.
      </DropdownMenuItem>
    </DropdownMenuContent>
  </DropdownMenu>

  <FavoriteAppsDialog v-model:open="allOpen" />
</template>
