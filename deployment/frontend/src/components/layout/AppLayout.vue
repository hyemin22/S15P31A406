<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { getSession } from '@/auth/runtime'
import { roleLabels, type UserRole } from '@/api/roles'
import { opsUrl } from '@/router/movedToOps'
import { APP_OWNER_VIEW_KEY, type AppDetailViewer } from './appOwnerView'
import GscLogo from './GscLogo.vue'
import { useUnreadNotifications } from './unreadNotifications'
import AppNavigation from './AppNavigation.vue'
import { useLnbIconOnly } from './lnbMedia'
import UserInfoDialog from './UserInfoDialog.vue'
import OnboardingTour from '@/components/onboarding/OnboardingTour.vue'
import { beginPageOnboarding, consumeOnboardingRequest } from '@/lib/onboarding'

interface NavItem {
  label: string
  to: string
  /** x-icon 이름 */
  icon: string
  /** 이 메뉴를 현재 위치로 표시할 라우트 이름 */
  routeNames: string[]
  /** 보는 사람이 그 앱의 제작자일 때만 이 메뉴로 표시할 라우트 이름 */
  ownerRouteNames?: string[]
  /** 보는 사람이 그 앱의 제작자가 아닐 때만 이 메뉴로 표시할 라우트 이름 */
  visitorRouteNames?: string[]
  roles: string[]
}

interface NavGroup {
  /** 비우면 그룹 제목 없이 맨 위에 둡니다. */
  label: string
  items: NavItem[]
}

const ALL_ROLES = ['DEVELOPER', 'REVIEWER', 'ADMIN']

// 화면을 만들면서 메뉴를 하나씩 더합니다(앱 스토어 · 앱 만들기 · 배포관리 · 가이드 · 설정).
// 앱 스토어를 맨 위에 둡니다(S15P31A406-363). 첫 그룹도 운영 · 설정처럼 그룹 이름 「포털」을 보입니다(S15P31A406-497).
const NAV_GROUPS: NavGroup[] = [
  {
    label: '포털',
    items: [
      {
        label: '앱 스토어',
        to: '/apps',
        icon: 'shopping-bag-01',
        routeNames: ['app-store'],
        visitorRouteNames: ['app-detail'],
        roles: ALL_ROLES,
      },
      {
        label: '앱 만들기',
        to: '/dashboard',
        icon: 'tool-02',
        // 주소는 북마크 · 링크 호환을 위해 /dashboard로 둡니다(S15P31A406-363).
        // 배포관리 메뉴가 생기기 전까지 여기서 들어가는 저장소 · 이관 · 배포 · 공개 요청 화면도 앱 만들기로 표시합니다.
        routeNames: [
          'dashboard',
          'project-repository',
          'project-transfer',
          'dev-deploy',
          'publish-request',
          'publish-request-status',
        ],
        // 제작자는 자기 앱 상세를 앱 만들기에서 관리하는 화면으로 봅니다.
        ownerRouteNames: ['app-detail'],
        roles: ALL_ROLES,
      },
      // 문의 게시판(S15P31A406-434). AI로 해결하기 어려운 오류 · 정책 질문을 관리자에게 전달합니다.
      // 메뉴 이름만 「문의하기」이고 화면 제목은 「문의」입니다(S15P31A406-497).
      {
        label: '문의하기',
        to: '/inquiries',
        icon: 'message-question-circle',
        routeNames: ['inquiry-list', 'inquiry-new', 'inquiry-detail'],
        roles: ALL_ROLES,
      },
      // GUIDE-01 가이드(S15P31A406-39). 사용 매뉴얼을 할 일 단위로 나눈 가이드입니다.
      {
        label: '가이드',
        to: '/guide',
        icon: 'file-06',
        routeNames: ['guide', 'guide-article'],
        roles: ALL_ROLES,
      },
    ],
  },
  {
    label: '운영',
    items: [
      {
        label: '배포 승인',
        to: '/approvals',
        icon: 'clipboard-check',
        routeNames: ['approval-list', 'approval-review'],
        roles: ['ADMIN', 'REVIEWER'],
      },
    ],
  },
  {
    label: '설정',
    items: [
      {
        label: 'AI 도구 연결',
        to: '/settings/ai-connections',
        icon: 'cpu-chip-01',
        routeNames: ['ai-connections'],
        roles: ALL_ROLES,
      },
    ],
  },
]

const route = useRoute()
const router = useRouter()
const session = getSession()
// 메뉴 글자가 숨는 폭(1280px 미만)에서는 마우스를 올리거나 포커스하면 메뉴 이름을 팝오버로 보여 줍니다(S15P31A406-497).
const { iconOnly, popoverDirection } = useLnbIconOnly()
/** 팝오버(x-tooltip)를 붙일 메뉴 항목의 id */
function itemId(item: NavItem): string {
  return `app-lnb${item.to.replace(/\//g, '-')}`
}
const { info, loggingOut, error } = session
const userInfoOpen = ref(false)
const onboardingOpen = ref(false)
watch(
  [() => info.value?.memberId, () => route.name],
  async ([memberId, pageName], _, onCleanup) => {
    onboardingOpen.value = false
    let current = true
    onCleanup(() => {
      current = false
    })
    // 이전 화면의 안내를 정리한 뒤 새 페이지의 안내를 엽니다.
    await nextTick()
    if (!current || !memberId || typeof pageName !== 'string') return
    consumeOnboardingRequest(memberId)
    const started = await beginPageOnboarding(memberId, pageName, () => current)
    if (current && started) onboardingOpen.value = true
  },
  { immediate: true },
)
const navigation = computed(() =>
  NAV_GROUPS.map((group) => ({
    ...group,
    items: group.items.filter((item) =>
      item.roles.some((role) => info.value?.roles.includes(role)),
    ),
  })).filter((group) => group.items.length > 0),
)
/** 앱 상세가 알려 주는 보는 사람의 자리. 앱 상세는 판정 전에 어느 메뉴도 표시하지 않아 잘못 표시했다가 바뀌지 않게 합니다. */
const appViewer = ref<AppDetailViewer | null>(null)
provide(APP_OWNER_VIEW_KEY, (viewer) => {
  appViewer.value = viewer
})
// 포털 전환(S15P31A406-388). 관리자는 헤더 오른쪽 버튼으로 운영 관리의 운영 현황으로 옮겨 갑니다(운영 관리 주소가 있을 때만).
const opsHome = computed(() =>
  info.value?.roles.includes('ADMIN') === true ? opsUrl('/services') : null,
)
const roleName = computed(() =>
  info.value?.roles.map((role) => roleLabels[role as UserRole] || role).join(', '),
)
// 오른쪽 버튼은 화면 폭과 관계없이 아이콘만 두고, 이름·역할은 팝오버와 화면 읽기용 이름으로 알려 줍니다(S15P31A406-497).
const accountLabel = computed(() =>
  info.value ? `내 정보(${info.value.name} · ${roleName.value})` : '내 정보',
)
// 헤더 알림 버튼. 화면이 바뀔 때와 30초마다 읽지 않은 알림 수를 다시 셉니다(운영 관리 헤더와 같음).
// 알림 API가 실패하면 버튼을 숨기고, 숨긴 동안은 30초 갱신을 건너뛰어 화면을 옮길 때만 다시 확인합니다.
const UNREAD_REFRESH_MS = 30_000
const MAX_BADGE_COUNT = 99
const { unreadCount, available, refreshUnreadCount } = useUnreadNotifications()
const unreadBadge = computed(() => {
  const count = unreadCount.value
  if (!count) return null
  return count > MAX_BADGE_COUNT ? `${MAX_BADGE_COUNT}+` : String(count)
})
const bellLabel = computed(() =>
  unreadCount.value ? `알림, 읽지 않은 알림 ${unreadCount.value}개` : '알림',
)
let refreshTimer: ReturnType<typeof setInterval> | undefined
onMounted(() => {
  void refreshUnreadCount()
  refreshTimer = setInterval(() => {
    if (available.value) void refreshUnreadCount()
  }, UNREAD_REFRESH_MS)
})
onBeforeUnmount(() => clearInterval(refreshTimer))
watch(
  () => route.fullPath,
  () => void refreshUnreadCount(),
)

async function logout() {
  await session.logout()
  if (!info.value) await router.replace('/login')
}

function isActive(item: NavItem): boolean {
  if (typeof route.name !== 'string') return false
  const viewerNames = appViewer.value
    ? {
        owner: item.ownerRouteNames,
        visitor: item.visitorRouteNames,
      }[appViewer.value]
    : undefined
  return item.routeNames.includes(route.name) || (viewerNames ?? []).includes(route.name)
}
</script>

<template>
  <div class="app-shell">
    <header class="app-gnb">
      <!-- 로고는 지금 보고 있는 포털의 첫 화면(앱 스토어)으로 갑니다. /는 로그인 가드를 거쳐 관리자를 운영 관리로 보내므로 쓰지 않습니다. -->
      <RouterLink to="/apps" class="app-gnb__brand">
        <GscLogo class="app-gnb__logo" />
        <span class="app-gnb__name">GSCode</span>
        <span class="app-gnb__service">GS칼텍스 개발 플랫폼</span>
      </RouterLink>
      <div class="app-gnb__end">
        <x-button
          id="app-gnb-help"
          shape="borderless"
          class="app-gnb__item"
          aria-label="시작 안내"
          aria-haspopup="dialog"
          @click="onboardingOpen = true"
        >
          <x-icon icon="help-circle" size="sm-md" />
        </x-button>
        <x-tooltip target-id="app-gnb-help" content="시작 안내" direction="bottom-end" />
        <!-- 버튼 이름은 aria-label과, 마우스를 올리거나 포커스하면 아래에 뜨는 팝오버(x-tooltip)로 알립니다(S15P31A406-497).
             오른쪽 끝에 몰린 버튼이라 팝오버 오른쪽 끝을 버튼에 맞춰 화면 밖으로 넘치지 않게 합니다. -->
        <template v-if="opsHome">
          <a
            id="app-gnb-switch"
            :href="opsHome"
            class="app-gnb__item app-gnb__switch"
            aria-label="운영 관리로 전환"
            data-testid="switch-portal"
          >
            <x-icon icon="switch-horizontal" size="sm-md" />
          </a>
          <x-tooltip target-id="app-gnb-switch" content="운영 관리로 전환" direction="bottom-end" />
        </template>
        <template v-if="available">
          <RouterLink
            id="app-gnb-bell"
            :to="{ name: 'notifications' }"
            :aria-label="bellLabel"
            :aria-current="route.name === 'notifications' ? 'page' : undefined"
            class="app-gnb__item app-gnb__bell"
          >
            <x-icon icon="bell-01" size="sm-md" />
            <span v-if="unreadBadge" class="app-gnb__badge" aria-hidden="true">
              {{ unreadBadge }}
            </span>
          </RouterLink>
          <x-tooltip target-id="app-gnb-bell" :content="bellLabel" direction="bottom-end" />
        </template>
        <!-- 내 정보는 사용자 정보 창으로 엽니다(S15P31A406-417). /account 주소는 같은 내용을 화면으로 보여 줍니다. -->
        <button
          id="app-gnb-account"
          type="button"
          class="app-gnb__item app-gnb__account"
          :aria-label="accountLabel"
          aria-haspopup="dialog"
          @click="userInfoOpen = true"
        >
          <x-icon icon="user-02" size="sm-md" />
        </button>
        <x-tooltip target-id="app-gnb-account" :content="accountLabel" direction="bottom-end" />
        <button
          id="app-gnb-logout"
          type="button"
          class="app-gnb__item app-gnb__logout"
          aria-label="로그아웃"
          :disabled="loggingOut"
          @click="logout"
        >
          <x-icon icon="log-out-01" size="sm-md" />
        </button>
        <x-tooltip target-id="app-gnb-logout" content="로그아웃" direction="bottom-end" />
      </div>
    </header>

    <nav aria-label="주 메뉴" class="app-lnb">
      <template v-for="group in navigation" :key="group.label">
        <div v-if="group.label" class="app-lnb__group">
          {{ group.label }}
        </div>
        <template v-for="item in group.items" :key="item.to">
          <RouterLink
            :id="itemId(item)"
            :to="item.to"
            :aria-current="isActive(item) ? 'page' : undefined"
            class="app-lnb__item"
            :class="{ 'app-lnb__item--active': isActive(item) }"
          >
            <x-icon :icon="item.icon" size="sm-md" />
            <!-- 가로 메뉴(md 미만)와 아이콘 세로 메뉴(md~xl 미만)는 아이콘만 보이고, 글자는 화면 읽기 프로그램용으로 남깁니다.
                 승인자 · 관리자는 글자를 다 보이려면 sm(640px)보다 넓은 폭이 필요하므로 운영 관리와 같이 md를 기준으로 합니다. -->
            <span class="app-lnb__label">{{ item.label }}</span>
          </RouterLink>
          <x-tooltip
            v-if="iconOnly"
            :target-id="itemId(item)"
            :content="item.label"
            :direction="popoverDirection"
          />
        </template>
      </template>
      <!-- 즐겨찾기 · 최근 방문은 모든 메뉴 뒤에 둡니다. -->
      <AppNavigation />
    </nav>

    <main class="app-main" :class="{ 'app-main--viewer': route.meta.appViewer }">
      <p v-if="error" role="alert" class="app-main__error">
        {{ error }}
      </p>
      <RouterView />
    </main>
    <UserInfoDialog v-model:open="userInfoOpen" :logging-out="loggingOut" @logout="logout" />
    <OnboardingTour
      v-if="info"
      :key="`${info.memberId}:${String(route.name)}`"
      v-model:open="onboardingOpen"
      :member-id="info.memberId"
    />
  </div>
</template>

<style scoped>
/* 앱 셸(DESIGN.md「Layout」): 위 GNB 48px(primary), 왼쪽 LNB 240px(다크), 회색 본문.
   md(768px) 미만은 LNB가 GNB 아래 가로 한 줄 아이콘 메뉴, 1280px 미만은 아이콘 세로 메뉴가 됩니다. */
.app-shell {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  grid-template-rows: var(--x-size-gnb-height) auto minmax(0, 1fr);
  min-height: 100vh;
  background: var(--x-color-bg-page);
}

/* GNB */
.app-gnb {
  position: sticky;
  top: 0;
  z-index: 20;
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  height: var(--x-size-gnb-height);
  padding: 0 var(--x-spacing-md);
  background: var(--x-color-bg-gnb);
  color: var(--x-color-fg-on-dark);
}
.app-gnb__brand {
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
/* 운영 관리 헤더와 같이 GS 심벌을 바탕 없이 두고, 로고에는 hover 배경을 두지 않습니다(S15P31A406-388). */
.app-gnb__logo {
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
}
.app-gnb__name {
  font-size: 15px;
  font-weight: 600;
  line-height: 24px;
}
.app-gnb__service {
  display: none;
  color: var(--x-color-fg-on-dark-secondary);
  font-size: 13px;
  line-height: 20px;
}
.app-gnb__end {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
  margin-left: auto;
}
/* 오른쪽 아이콘 버튼(전환 · 알림 · 내 정보 · 로그아웃): 32px 정사각형 · 20px 아이콘 · 4px 간격으로 맞춥니다(운영 관리 헤더와 같음). */
.app-gnb__item {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-md);
  height: var(--x-size-base-md);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-color-fg-on-dark);
  font: inherit;
  cursor: pointer;
}
.app-gnb__item:hover,
.app-gnb__item[aria-current='page'],
.app-gnb__item.router-link-active {
  background: var(--x-color-bg-on-dark-selected);
}
.app-gnb__item:disabled {
  opacity: var(--x-opacity-disabled);
  cursor: not-allowed;
}
.app-gnb__bell {
  position: relative;
}
/* 읽지 않은 수: 흰 알약 + primary 글자 */
.app-gnb__badge {
  position: absolute;
  top: calc(-1 * var(--x-spacing-2xs));
  right: calc(-1 * var(--x-spacing-xs));
  display: grid;
  place-items: center;
  min-width: 18px;
  height: 18px;
  padding: 0 var(--x-spacing-xs);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-primary-bold);
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
}

/* LNB */
.app-lnb {
  display: flex;
  gap: var(--x-spacing-2xs);
  padding: var(--x-spacing-xs) var(--x-spacing-sm);
  overflow-x: auto;
  background: var(--x-color-bg-lnb);
  color: var(--x-color-fg-on-dark-secondary);
}
.app-lnb__group {
  display: none;
  padding: var(--x-spacing-lg) var(--x-spacing-lg) var(--x-spacing-xs);
  color: var(--x-color-fg-on-dark-tertiary);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}
.app-lnb__item {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-sm);
  width: 44px;
  height: 44px;
  border-radius: var(--x-radius-sm);
  color: var(--x-color-fg-on-dark-secondary);
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
  white-space: nowrap;
}
.app-lnb__item:hover {
  background: var(--x-color-bg-on-dark-selected);
  color: var(--x-color-fg-on-dark);
}
.app-lnb__item--active,
.app-lnb__item--active:hover {
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-on-dark);
}
.app-lnb__item:focus-visible {
  outline: 2px solid var(--x-color-fg-on-dark);
  outline-offset: -2px;
}
/* 1280px 미만: 글자는 화면 읽기 프로그램에만 남깁니다(sr-only와 같은 값). */
.app-lnb__label {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

/* 본문: 회색 배경 위 흰 카드, 페이지 사이 간격 12px */
.app-main {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  width: 100%;
  min-width: 0;
  max-width: 1320px;
  padding: var(--x-spacing-lg) var(--x-spacing-lg) var(--x-spacing-4xl);
}
.app-main--viewer {
  max-width: none;
  min-height: 70dvh;
  padding: 0;
  gap: 0;
}
.app-main__error {
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}

/* md(768px)~1279px는 운영 관리와 같이 왼쪽 메뉴를 아이콘만 있는 세로 줄로 접어 본문 폭을 넓힙니다(S15P31A406-497).
   메뉴 이름은 팝오버(x-tooltip)와 화면 읽기용 글자로 알리고, 1280px부터 그룹 이름 · 메뉴 이름을 함께 보입니다. */
@media (min-width: 768px) {
  .app-shell {
    grid-template-columns: calc(44px + 2 * var(--x-spacing-sm)) minmax(0, 1fr);
    grid-template-rows: var(--x-size-gnb-height) minmax(0, 1fr);
  }
  .app-gnb {
    padding: 0 var(--x-spacing-lg-xl) 0 var(--x-spacing-lg);
  }
  .app-gnb__service {
    display: inline;
  }
  .app-lnb {
    position: sticky;
    top: var(--x-size-gnb-height);
    flex-direction: column;
    align-self: start;
    height: calc(100vh - var(--x-size-gnb-height));
    padding: var(--x-spacing-sm);
    overflow-x: hidden;
    overflow-y: auto;
  }
  .app-main {
    padding: var(--x-spacing-lg-xl) var(--x-spacing-lg-xl) var(--x-spacing-5xl);
  }
  .app-main--viewer {
    height: calc(100dvh - var(--x-size-gnb-height));
    min-height: 0;
    padding: 0;
  }
}
@media (min-width: 1280px) {
  .app-shell {
    grid-template-columns: var(--x-size-lnb-width) minmax(0, 1fr);
  }
  .app-lnb {
    gap: 0;
    padding: var(--x-spacing-sm) 0;
  }
  .app-lnb__group {
    display: block;
  }
  .app-lnb__item {
    justify-content: flex-start;
    width: auto;
    padding: 0 var(--x-spacing-lg);
    border-radius: 0;
  }
  .app-lnb__label {
    position: static;
    width: auto;
    height: auto;
    margin: 0;
    overflow: visible;
    clip: auto;
  }
}
</style>
