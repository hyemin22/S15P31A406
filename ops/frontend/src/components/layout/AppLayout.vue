<script setup lang="ts">
import type { Component } from 'vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute } from 'vue-router'
import {
  ActivityIcon,
  ArchiveIcon,
  BellIcon,
  DatabaseIcon,
  LayoutGridIcon,
  LayoutTemplateIcon,
  LogOut,
  ScrollTextIcon,
  UserRound,
  UsersRoundIcon,
} from '@lucide/vue'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import { accountUrl, loadProfile, logout, roleName, type Profile } from '@/auth/account'
import { useUnreadNotificationCount } from '@/composables/useUnreadNotificationCount'
import GscLogo from './GscLogo.vue'

interface NavItem {
  label: string
  to: string
  icon: Component
  /** 이 메뉴를 현재 위치로 표시할 라우트 이름 */
  routeNames: string[]
}

const NAV_ITEMS: NavItem[] = [
  {
    label: '운영 현황',
    to: '/services',
    icon: ActivityIcon,
    routeNames: ['service-list', 'service-detail'],
  },
  {
    label: '비활성 서비스',
    to: '/services/inactive',
    icon: ArchiveIcon,
    routeNames: ['inactive-services'],
  },
  { label: '앱 관리', to: '/apps', icon: LayoutGridIcon, routeNames: ['app-management'] },
  {
    label: '데이터 소스',
    to: '/data-sources',
    icon: DatabaseIcon,
    routeNames: ['data-sources'],
  },
  {
    label: '템플릿 관리',
    to: '/templates',
    icon: LayoutTemplateIcon,
    routeNames: ['templates'],
  },
  { label: '사용자 · 역할', to: '/users', icon: UsersRoundIcon, routeNames: ['user-management'] },
  {
    label: '개발 규칙',
    to: '/rules',
    icon: ScrollTextIcon,
    routeNames: ['rules'],
  },
]

const route = useRoute()

function isActive(item: NavItem): boolean {
  return typeof route.name === 'string' && item.routeNames.includes(route.name)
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

// 사용자 메뉴. 배포 포털 헤더와 같이 이름·역할(누르면 포털의 내 정보)과 로그아웃을 둡니다.
const profile = ref<Profile | null>(null)
const account = accountUrl()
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
  <div
    class="grid min-h-screen grid-cols-1 grid-rows-[auto_auto_minmax(0,1fr)] md:grid-cols-[240px_minmax(0,1fr)] md:grid-rows-[59px_minmax(0,1fr)]"
  >
    <header
      class="border-gs-gradient sticky top-0 z-20 col-span-full flex h-14 items-center gap-4 bg-card px-3 md:h-[59px] md:pr-6 md:pl-5"
    >
      <RouterLink to="/" class="flex flex-none items-center gap-2.5 text-foreground">
        <GscLogo class="size-8" />
        <span class="text-[17px] leading-6 font-bold text-primary">GSCode</span>
        <span class="border-l pl-2.5 text-xs whitespace-nowrap text-muted-foreground">
          운영 관리
        </span>
        <span
          class="hidden items-center gap-2.5 text-xs whitespace-nowrap text-muted-foreground md:flex"
        >
          <span aria-hidden="true">·</span>GS칼텍스 개발 플랫폼
        </span>
      </RouterLink>
      <div class="ml-auto flex min-w-0 items-center gap-3">
        <RouterLink
          :to="{ name: 'notifications' }"
          :aria-label="bellLabel"
          :title="bellLabel"
          :aria-current="route.name === 'notifications' ? 'page' : undefined"
          class="relative grid size-10 shrink-0 place-items-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground"
        >
          <BellIcon class="size-5" aria-hidden="true" />
          <span
            v-if="unreadBadge"
            class="absolute top-0.5 right-0.5 grid h-[18px] min-w-[18px] place-items-center rounded-full bg-primary px-1 text-xs leading-none font-bold text-primary-foreground"
            aria-hidden="true"
          >
            {{ unreadBadge }}
          </span>
        </RouterLink>
        <template v-if="profile">
          <component
            :is="account ? 'a' : 'span'"
            :href="account ?? undefined"
            class="flex min-w-0 items-center gap-2 rounded-lg p-1 hover:bg-muted"
            :aria-label="account ? '내 정보' : undefined"
          >
            <span
              class="grid size-8 shrink-0 place-items-center rounded-lg bg-brand-soft text-brand"
              ><UserRound class="size-4"
            /></span>
            <span class="hidden min-w-0 text-sm sm:block"
              ><span class="block truncate font-semibold">{{ profile.name }}</span
              ><span class="block text-xs text-muted-foreground">{{
                roleName(profile.role)
              }}</span></span
            >
          </component>
          <Button
            variant="ghost"
            size="sm"
            aria-label="로그아웃"
            :disabled="loggingOut"
            @click="signOut"
            ><LogOut aria-hidden="true" /><span class="hidden sm:inline">로그아웃</span></Button
          >
        </template>
      </div>
    </header>

    <nav
      aria-label="주 메뉴"
      class="flex gap-0.5 overflow-x-auto border-b bg-sidebar p-2 md:sticky md:top-[59px] md:h-[calc(100vh-59px)] md:flex-col md:self-start md:border-r md:border-b-0 md:px-3 md:pt-3 md:pb-4"
    >
      <div
        class="hidden px-3 pt-4 pb-1 text-xs leading-[18px] font-medium text-muted-foreground md:block"
      >
        운영
      </div>
      <RouterLink
        v-for="item in NAV_ITEMS"
        :key="item.to"
        :to="item.to"
        :aria-current="isActive(item) ? 'page' : undefined"
        :title="item.label"
        :class="
          cn(
            'relative flex h-11 w-11 flex-none items-center justify-center gap-2 rounded-lg font-medium whitespace-nowrap text-sidebar-foreground hover:bg-muted md:w-auto md:justify-start md:px-3',
            isActive(item) &&
              'bg-sidebar-accent font-bold text-sidebar-accent-foreground hover:bg-sidebar-accent md:before:absolute md:before:top-2 md:before:bottom-2 md:before:-left-3 md:before:w-[3px] md:before:rounded-r-[3px] md:before:bg-sidebar-primary',
          )
        "
      >
        <component
          :is="item.icon"
          :class="
            cn(
              'size-5',
              isActive(item) ? 'text-sidebar-accent-foreground' : 'text-muted-foreground',
            )
          "
          aria-hidden="true"
        />
        <!-- 가로 메뉴(md 미만)는 가로 스크롤이 생기지 않게 아이콘만 보이고, 글자는 화면 읽기 프로그램용으로 남깁니다.
             앱 관리 · 데이터 소스가 더해져(S15P31A406-306) 글자를 다 보이려면 약 800px이 필요하므로 배포 포털처럼 md를 기준으로 합니다. -->
        <span class="sr-only md:not-sr-only">{{ item.label }}</span>
      </RouterLink>
    </nav>

    <main
      class="flex w-full max-w-[1320px] min-w-0 flex-col gap-6 px-4 pt-5 pb-12 md:px-10 md:pt-8 md:pb-16"
    >
      <p
        v-if="logoutError"
        role="alert"
        class="rounded-lg border border-destructive/20 bg-destructive/5 p-3 text-sm text-destructive"
      >
        {{ logoutError }}
      </p>
      <RouterView />
    </main>
  </div>
</template>
