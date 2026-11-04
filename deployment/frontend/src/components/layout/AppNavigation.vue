<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { getSession } from '@/auth/runtime'
import type { XDropHolderItem } from '@/components/x'
import { appViewRoute, type AppEnvironment } from '@/lib/appFrame'
import { SIDEBAR_FAVORITE_LIMIT, useFavorites } from '@/lib/favorites'
import { useRecentApps } from '@/lib/recentApps'
import SkeletonNavRows from '@/components/common/skeleton/SkeletonNavRows.vue'
import FavoriteAppsDialog from './FavoriteAppsDialog.vue'
import { useLnbIconOnly } from './lnbMedia'

// 사이드바 맨 끝의 「즐겨찾기」(서버, 조회수 순 5개 + 전체 보기 창)와 「최근 방문」(이 브라우저, 최근 5개).
// 1280px 이상은 사이드바에 펼쳐 보이고, 그보다 좁으면(주 메뉴가 가로 한 줄 · 아이콘 세로 줄) 아이콘 메뉴 항목 두 개만 두고 누르면 서브 메뉴로 엽니다.
const route = useRoute()
const session = getSession()
const { favorites, totalCount, loading, failed, refreshFavorites, setFavoriteOwner } =
  useFavorites()
const { recentApps, loadRecentApps, onStorage } = useRecentApps()
const allOpen = ref(false)
const favoriteMenuOpen = ref(false)
const recentMenuOpen = ref(false)
// 아이콘 메뉴 항목의 이름 팝오버. 주 메뉴와 같은 방향으로 띄우고, 서브 메뉴가 열려 있을 때는 띄우지 않습니다(S15P31A406-497).
// 서브 메뉴는 가로 메뉴에서는 아래로, 아이콘 세로 메뉴에서는 메뉴 옆(오른쪽)으로 펼칩니다.
const { iconOnly, vertical, popoverDirection } = useLnbIconOnly()
const menuSide = computed(() => (vertical.value ? 'right' : 'bottom'))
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

// 서브 메뉴 항목: 앱은 링크, 그 밖은 다시 불러오기 · 안내 · 전체 보기입니다.
const favoriteMenu = computed<XDropHolderItem[]>(() => {
  const items: XDropHolderItem[] = favorites.value.map((app) => ({
    value: app.projectId,
    text: app.name,
    icon: 'layout-alt-01',
    to: appViewRoute(app.projectId, 'live'),
    current: isCurrent(app.projectId, 'live'),
  }))
  if (failed.value)
    items.push({ value: 'retry', text: '즐겨찾기를 불러오지 못했어요. 다시 불러오기' })
  else if (!favorites.value.length)
    items.push({
      value: 'empty',
      text: loading.value ? '불러오는 중…' : '앱 스토어에서 별표를 눌러 더해 보세요.',
      disabled: true,
    })
  if (hasMore.value)
    items.push({
      value: 'all',
      text: '전체 보기',
      srText: ` 즐겨찾기 ${totalCount.value}개`,
      separator: true,
    })
  return items
})

const recentMenu = computed<XDropHolderItem[]>(() =>
  recentApps.value.length
    ? recentApps.value.map((app) => ({
        value: `${app.projectId}:${app.environment}`,
        text: app.name,
        icon: 'layout-alt-01',
        to: appViewRoute(app.projectId, app.environment),
        current: isCurrent(app.projectId, app.environment),
        badge:
          app.environment === 'preview' ? { text: '확인용', color: 'warning' as const } : undefined,
      }))
    : [{ value: 'empty', text: '최근에 연 앱이 없습니다.', disabled: true }],
)

function onFavoriteMenu(item: XDropHolderItem) {
  if (item.value === 'retry') refresh(true)
  else if (item.value === 'all') openAll()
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
</script>

<template>
  <!-- 1280px 이상: 사이드바에 펼쳐 둡니다. 앱 항목은 LNB 2depth(36px · 13px/400) 모양입니다. -->
  <section aria-labelledby="nav-favorites-title" class="lnb-section lnb-section--first">
    <div class="lnb-section__head">
      <h2 id="nav-favorites-title" class="lnb-section__title">즐겨찾기</h2>
      <x-button
        v-if="hasMore"
        shape="hyperlink"
        size="small"
        class="lnb-link-button"
        @click="allOpen = true"
        >전체 보기<span class="sr-only"> 즐겨찾기 {{ totalCount }}개</span></x-button
      >
    </div>
    <SkeletonNavRows v-if="loading && !favorites.length" label="즐겨찾기를 불러오는 중" />
    <div class="lnb-section__list">
      <RouterLink
        v-for="app in favorites"
        :key="app.projectId"
        :to="appViewRoute(app.projectId, 'live')"
        :aria-current="isCurrent(app.projectId, 'live') ? 'page' : undefined"
        class="lnb-sub-item"
        :class="{ 'lnb-sub-item--active': isCurrent(app.projectId, 'live') }"
      >
        <x-icon icon="layout-alt-01" />
        <span class="lnb-sub-item__name" :title="app.name">{{ app.name }}</span>
      </RouterLink>
    </div>
    <p v-if="!loading && !failed && !favorites.length" class="lnb-section__note">
      앱 스토어에서 별표를 눌러 더해 보세요.
    </p>
    <div v-if="failed" class="lnb-section__note">
      <p>즐겨찾기를 불러오지 못했어요.</p>
      <x-button shape="hyperlink" size="small" class="lnb-link-button" @click="refresh(true)"
        >다시 불러오기</x-button
      >
    </div>
  </section>

  <section aria-labelledby="nav-recent-title" class="lnb-section">
    <div class="lnb-section__head">
      <h2 id="nav-recent-title" class="lnb-section__title">최근 방문</h2>
    </div>
    <div class="lnb-section__list">
      <RouterLink
        v-for="app in recentApps"
        :key="`${app.projectId}:${app.environment}`"
        :to="appViewRoute(app.projectId, app.environment)"
        :aria-current="isCurrent(app.projectId, app.environment) ? 'page' : undefined"
        class="lnb-sub-item"
        :class="{ 'lnb-sub-item--active': isCurrent(app.projectId, app.environment) }"
      >
        <x-icon icon="layout-alt-01" />
        <span class="lnb-sub-item__name" :title="app.name">{{ app.name }}</span>
        <x-badge v-if="app.environment === 'preview'" color="warning" size="small">확인용</x-badge>
      </RouterLink>
    </div>
    <p v-if="!recentApps.length" class="lnb-section__note">최근에 연 앱이 없습니다.</p>
  </section>

  <!-- 1280px 미만: 메뉴 끝에 두 메뉴만 두고, 누르면 목록을 서브 메뉴로 엽니다.
       팝오버는 서브 메뉴 버튼의 id(서브 메뉴가 이름으로 씀)를 바꾸지 않게 감싼 요소에 붙입니다. -->
  <span id="lnb-menu-favorites" class="lnb-menu">
    <x-drop-holder
      v-model:open="favoriteMenuOpen"
      :items="favoriteMenu"
      :side="menuSide"
      @click-menu="onFavoriteMenu"
    >
      <button type="button" class="lnb-menu-trigger">
        <x-icon icon="star-01" size="sm-md" />
        <span class="sr-only">즐겨찾기</span>
      </button>
    </x-drop-holder>
  </span>
  <x-tooltip
    v-if="iconOnly && !favoriteMenuOpen"
    target-id="lnb-menu-favorites"
    content="즐겨찾기"
    :direction="popoverDirection"
  />

  <span id="lnb-menu-recent" class="lnb-menu">
    <x-drop-holder v-model:open="recentMenuOpen" :items="recentMenu" :side="menuSide">
      <button type="button" class="lnb-menu-trigger">
        <x-icon icon="clock-rewind" size="sm-md" />
        <span class="sr-only">최근 방문</span>
      </button>
    </x-drop-holder>
  </span>
  <x-tooltip
    v-if="iconOnly && !recentMenuOpen"
    target-id="lnb-menu-recent"
    content="최근 방문"
    :direction="popoverDirection"
  />

  <FavoriteAppsDialog v-model:open="allOpen" />
</template>

<style scoped>
/* 펼친 구역은 1280px 이상에서만 보입니다. 다크 LNB 위 글자색은 AppLayout과 같습니다. */
.lnb-section {
  display: none;
  flex-direction: column;
}
.lnb-section--first {
  margin-top: var(--x-spacing-sm);
  padding-top: var(--x-spacing-xs);
  border-top: var(--x-border-width-md) solid var(--x-color-bg-on-dark-selected);
}
.lnb-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg) var(--x-spacing-lg) var(--x-spacing-xs);
}
.lnb-section__title {
  margin: 0;
  color: var(--x-color-fg-on-dark-tertiary);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}
.lnb-section__list {
  display: flex;
  flex-direction: column;
}
.lnb-section__note {
  padding: var(--x-spacing-xs) var(--x-spacing-lg) var(--x-spacing-xs) var(--x-spacing-xl);
  color: var(--x-color-fg-on-dark-tertiary);
  font-size: 12px;
  line-height: 18px;
}
/* x-button hyperlink를 다크 LNB 위 작은 글자 링크로 씁니다. */
.lnb-link-button:not(.x-button--disabled) {
  --x-button-fg: var(--x-color-fg-on-dark-secondary);
  font-size: 12px;
}
.lnb-link-button:not(.x-button--disabled):hover {
  --x-button-fg: var(--x-color-fg-on-dark);
}
.lnb-sub-item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  height: 36px;
  padding: 0 var(--x-spacing-lg) 0 var(--x-spacing-xl);
  color: var(--x-color-fg-on-dark-secondary);
  font-size: 13px;
  font-weight: 400;
  line-height: 20px;
}
.lnb-sub-item:hover {
  background: var(--x-color-bg-on-dark-selected);
  color: var(--x-color-fg-on-dark);
}
.lnb-sub-item--active,
.lnb-sub-item--active:hover {
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-on-dark);
}
.lnb-sub-item:focus-visible {
  outline: 2px solid var(--x-color-fg-on-dark);
  outline-offset: -2px;
}
.lnb-sub-item__name {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 1280px 미만(가로 메뉴 · 아이콘 세로 메뉴)에만 보이며, 주 메뉴 항목처럼 아이콘만 보입니다(글자는 sr-only, 이름은 팝오버). */
.lnb-menu {
  display: flex;
  flex: none;
}
.lnb-menu-trigger {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-color-fg-on-dark-secondary);
  cursor: pointer;
}
.lnb-menu-trigger:hover,
.lnb-menu-trigger[data-state='open'] {
  background: var(--x-color-bg-on-dark-selected);
  color: var(--x-color-fg-on-dark);
}
.lnb-menu-trigger:focus-visible {
  outline: 2px solid var(--x-color-fg-on-dark);
  outline-offset: -2px;
}

@media (min-width: 1280px) {
  .lnb-section {
    display: flex;
  }
  .lnb-menu {
    display: none;
  }
}
</style>
