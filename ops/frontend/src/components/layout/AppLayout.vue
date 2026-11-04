<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute } from 'vue-router'
import { useMediaQuery } from '@vueuse/core'
import {
  accountUrl,
  loadProfile,
  logout,
  portalPageUrl,
  roleName,
  type Profile,
} from '@/auth/account'
import { useUnreadNotificationCount } from '@/composables/useUnreadNotificationCount'
import GscLogo from './GscLogo.vue'

interface NavItem {
  label: string
  to: string
  /** ICONS.md 아이콘 이름 */
  icon: string
  /** 이 메뉴를 현재 위치로 표시할 라우트 이름 */
  routeNames: string[]
}

const NAV_ITEMS: NavItem[] = [
  {
    label: '운영 현황',
    to: '/services',
    icon: 'activity',
    routeNames: ['service-list', 'service-detail'],
  },
  {
    label: '데이터 소스',
    to: '/data-sources',
    icon: 'database-01',
    routeNames: ['data-sources'],
  },
  {
    label: '템플릿 관리',
    to: '/templates',
    icon: 'layout-alt-01',
    routeNames: ['templates'],
  },
  { label: '사용자 · 역할', to: '/users', icon: 'users-01', routeNames: ['user-management'] },
  {
    label: '개발 규칙',
    to: '/rules',
    icon: 'notification-text',
    routeNames: ['rules'],
  },
  // 관리자 알림 보내기(NOTI-05). 내 알림은 배포 포털에 있고 헤더 알림 버튼으로 갑니다.
  {
    label: '알림 보내기',
    to: '/notifications/send',
    icon: 'send-01',
    routeNames: ['notification-send'],
  },
]

const route = useRoute()

function isActive(item: NavItem): boolean {
  return typeof route.name === 'string' && item.routeNames.includes(route.name)
}

// 메뉴 글자가 숨는 폭(1280px 미만)에서는 마우스를 올리거나 포커스하면 메뉴 이름을 팝오버로 보여 줍니다(S15P31A406-497).
// 아이콘 세로 메뉴(768px 이상)는 오른쪽, 가로 메뉴(768px 미만)는 아래로 띄웁니다. 값은 아래 CSS 미디어 쿼리와 같습니다.
const iconOnly = useMediaQuery('(max-width: 1279px)')
const vertical = useMediaQuery('(min-width: 768px)')
const popoverDirection = computed(() => (vertical.value ? 'right' : 'bottom'))
/** 팝오버(x-tooltip)를 붙일 메뉴 항목의 id */
function itemId(item: NavItem): string {
  return `app-lnb${item.to.replace(/\//g, '-')}`
}

// 헤더 알림 배지. 화면이 바뀔 때와 30초마다 읽지 않은 알림 수를 다시 셉니다(운영 화면의 갱신 주기와 같음).
const UNREAD_REFRESH_MS = 30_000
const MAX_BADGE_COUNT = 99
const { unreadCount, failed, refreshUnreadCount } = useUnreadNotificationCount()
let refreshTimer: ReturnType<typeof setInterval> | undefined

const unreadBadge = computed(() => {
  const count = unreadCount.value
  if (!count) return null
  return count > MAX_BADGE_COUNT ? `${MAX_BADGE_COUNT}+` : String(count)
})
const bellLabel = computed(() => {
  if (failed.value) return '알림 (읽지 않은 알림 수를 불러오지 못했습니다)'
  return unreadCount.value ? `알림, 읽지 않은 알림 ${unreadCount.value}개` : '알림'
})

// 사용자 메뉴. 배포 포털 헤더와 같이 내 정보(누르면 포털의 내 정보)와 로그아웃을 둡니다.
// 오른쪽 버튼은 화면 폭과 관계없이 아이콘만 두고, 이름·역할은 팝오버와 화면 읽기용 이름으로 알려 줍니다(S15P31A406-497).
const profile = ref<Profile | null>(null)
const who = computed(() =>
  profile.value ? `${profile.value.name} · ${roleName(profile.value.role)}` : '',
)
const account = accountUrl()
// 내 알림은 배포 포털 화면입니다. 포털 주소가 없으면(로컬 npm run dev) 링크 없이 읽지 않은 수만 보여 줍니다.
const portalNotifications = portalPageUrl('/notifications')
const accountLabel = computed(() => (account ? `내 정보(${who.value})` : who.value))
// 포털 전환(S15P31A406-388). 관리자는 헤더 오른쪽 버튼으로 배포 포털의 앱 스토어로 옮겨 갑니다(포털 주소가 있을 때만).
const portalHome = computed(() => (profile.value?.role === 'ADMIN' ? portalPageUrl('/apps') : null))
const loggingOut = ref(false)
const logoutError = ref('')

async function signOut() {
  loggingOut.value = true
  logoutError.value = ''
  if (!(await logout())) {
    logoutError.value = '로그아웃하지 못했습니다. 연결을 확인하고 다시 시도해 주세요.'
  }
  loggingOut.value = false
}

onMounted(() => {
  void loadProfile().then((value) => (profile.value = value))
  void refreshUnreadCount()
  refreshTimer = setInterval(() => void refreshUnreadCount(), UNREAD_REFRESH_MS)
})
onBeforeUnmount(() => clearInterval(refreshTimer))
watch(
  () => route.fullPath,
  () => void refreshUnreadCount(),
)
</script>

<template>
  <!-- 앱 셸(GSC X 실측): 위 GNB 48px(primary), 왼쪽 LNB 240px(다크), 회색 본문. 768px 미만은 LNB가 가로 아이콘 줄이 됩니다. -->
  <div class="app-shell">
    <header class="app-gnb">
      <RouterLink to="/" class="app-gnb__home">
        <GscLogo class="app-gnb__logo" />
        <span class="app-gnb__title">GSCode</span>
        <!-- GSCode · GS칼텍스 개발 플랫폼 · 운영 관리 순서. 좁은 화면은 가운데 보조 글자만 숨기고 「운영 관리」는 남깁니다(S15P31A406-388). -->
        <span class="app-gnb__subtitle">GS칼텍스 개발 플랫폼<span aria-hidden="true">·</span></span>
        <span class="app-gnb__service">운영 관리</span>
      </RouterLink>
      <div class="app-gnb__end">
        <!-- 버튼 이름은 aria-label과, 마우스를 올리거나 포커스하면 아래에 뜨는 팝오버(x-tooltip)로 알립니다(S15P31A406-497).
             오른쪽 끝에 몰린 버튼이라 팝오버 오른쪽 끝을 버튼에 맞춰 화면 밖으로 넘치지 않게 합니다. -->
        <template v-if="portalHome">
          <a
            id="app-gnb-switch"
            :href="portalHome"
            class="app-gnb__item app-gnb__switch"
            aria-label="배포 포털로 전환"
            data-testid="switch-portal"
          >
            <x-icon icon="switch-horizontal" size="sm-md" />
          </a>
          <x-tooltip target-id="app-gnb-switch" content="배포 포털로 전환" direction="bottom-end" />
        </template>
        <component
          :is="portalNotifications ? 'a' : 'span'"
          id="app-gnb-bell"
          :href="portalNotifications ?? undefined"
          :role="portalNotifications ? undefined : 'img'"
          :aria-label="bellLabel"
          class="app-gnb__item app-gnb__bell"
        >
          <x-icon icon="bell-01" size="sm-md" />
          <span v-if="unreadBadge" class="app-gnb__badge" aria-hidden="true">
            {{ unreadBadge }}
          </span>
        </component>
        <x-tooltip target-id="app-gnb-bell" :content="bellLabel" direction="bottom-end" />
        <template v-if="profile">
          <component
            :is="account ? 'a' : 'span'"
            id="app-gnb-account"
            :href="account ?? undefined"
            class="app-gnb__item app-gnb__account"
            :role="account ? undefined : 'img'"
            :aria-label="accountLabel"
          >
            <x-icon icon="user-02" size="sm-md" />
          </component>
          <x-tooltip target-id="app-gnb-account" :content="accountLabel" direction="bottom-end" />
          <button
            id="app-gnb-logout"
            type="button"
            class="app-gnb__item app-gnb__logout"
            aria-label="로그아웃"
            :disabled="loggingOut"
            @click="signOut"
          >
            <x-icon icon="log-out-01" size="sm-md" />
          </button>
          <x-tooltip target-id="app-gnb-logout" content="로그아웃" direction="bottom-end" />
        </template>
      </div>
    </header>

    <nav aria-label="주 메뉴" class="app-lnb">
      <div class="app-lnb__group">운영</div>
      <template v-for="item in NAV_ITEMS" :key="item.to">
        <RouterLink
          :id="itemId(item)"
          :to="item.to"
          :aria-current="isActive(item) ? 'page' : undefined"
          class="app-lnb__item"
          :class="{ 'app-lnb__item--current': isActive(item) }"
        >
          <x-icon :icon="item.icon" size="sm-md" />
          <!-- 가로 메뉴(768px 미만)는 가로 스크롤이 생기지 않게 아이콘만 보이고, 글자는 화면 읽기 프로그램용으로 남깁니다.
               앱 관리 · 데이터 소스가 더해져(S15P31A406-306) 글자를 다 보이려면 약 800px이 필요하므로 배포 포털처럼 768px을 기준으로 합니다. -->
          <span class="app-lnb__label">{{ item.label }}</span>
        </RouterLink>
        <x-tooltip
          v-if="iconOnly"
          :target-id="itemId(item)"
          :content="item.label"
          :direction="popoverDirection"
        />
      </template>
    </nav>

    <main class="app-main">
      <p v-if="logoutError" role="alert" class="app-main__alert">
        {{ logoutError }}
      </p>
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  grid-template-rows: auto auto minmax(0, 1fr);
  min-height: 100vh;
  background: var(--x-color-bg-page);
}

/* ── GNB ── */
.app-gnb {
  position: sticky;
  top: 0;
  z-index: 20;
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: var(--x-spacing-lg);
  height: var(--x-size-gnb-height);
  padding: 0 var(--x-spacing-md);
  background: var(--x-color-bg-gnb);
  color: var(--x-color-fg-on-dark);
}
.app-gnb__home {
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.app-gnb__logo {
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
}
.app-gnb__title {
  color: var(--x-color-fg-on-dark);
  font-size: 15px;
  font-weight: 600;
  line-height: 24px;
}
.app-gnb__service,
.app-gnb__subtitle {
  color: var(--x-color-fg-on-dark-secondary);
  font-size: 13px;
  line-height: 20px;
  white-space: nowrap;
}
.app-gnb__subtitle {
  display: none;
  gap: var(--x-spacing-sm);
}
.app-gnb__end {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
  margin-left: auto;
}
/* 오른쪽 아이콘 버튼(전환 · 알림 · 내 정보 · 로그아웃): 32px 정사각형 · 20px 아이콘 · 4px 간격으로 맞춥니다(배포 포털 헤더와 같음). */
.app-gnb__item {
  display: inline-flex;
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
.app-gnb__item--current {
  background: var(--x-color-bg-on-dark-selected);
}
.app-gnb__item:disabled {
  opacity: var(--x-opacity-disabled);
  cursor: not-allowed;
}
.app-gnb__bell {
  position: relative;
}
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
  color: var(--x-color-fg-primary);
  font-size: 12px;
  font-weight: 700;
  line-height: 1;
}
span.app-gnb__account,
span.app-gnb__bell {
  cursor: default;
}

/* ── LNB: 768px 미만은 가로 한 줄 아이콘 메뉴 ── */
.app-lnb {
  display: flex;
  gap: var(--x-spacing-2xs);
  overflow-x: auto;
  padding: var(--x-spacing-sm);
  background: var(--x-color-bg-lnb);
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
.app-lnb__item--current,
.app-lnb__item--current:hover {
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-primary-invert);
}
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

/* ── 본문 ── */
.app-main {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  width: 100%;
  min-width: 0;
  padding: var(--x-spacing-lg-xl);
}
.app-main__alert {
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-error);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}

/* 768~1279px는 왼쪽 메뉴를 아이콘만 있는 세로 줄로 접어 본문 폭을 넓힙니다. 메뉴 이름은 팝오버(x-tooltip)와 화면 읽기용 글자로 남습니다.
   1280px부터 메뉴 이름을 함께 보입니다. */
@media (min-width: 768px) {
  .app-shell {
    grid-template-columns: calc(44px + 2 * var(--x-spacing-sm)) minmax(0, 1fr);
    grid-template-rows: var(--x-size-gnb-height) minmax(0, 1fr);
  }
  .app-gnb {
    padding: 0 var(--x-spacing-lg-xl) 0 var(--x-spacing-lg);
  }
  .app-gnb__subtitle {
    display: inline-flex;
  }
  .app-lnb {
    position: sticky;
    top: var(--x-size-gnb-height);
    flex-direction: column;
    align-self: start;
    height: calc(100vh - var(--x-size-gnb-height));
    overflow-x: hidden;
    overflow-y: auto;
  }
}
@media (min-width: 1280px) {
  .app-shell {
    grid-template-columns: var(--x-size-lnb-width) minmax(0, 1fr);
  }
  .app-lnb {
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
