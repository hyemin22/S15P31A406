<script setup lang="ts">
import type { Component } from 'vue'
import { computed, onBeforeUnmount, onMounted, watch } from 'vue'
import { RouterLink, RouterView, useRoute } from 'vue-router'
import { ActivityIcon, ArchiveIcon, BellIcon, ScrollTextIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'
import { useUnreadNotificationCount } from '@/composables/useUnreadNotificationCount'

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

onMounted(() => {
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
        <span
          class="grid size-8 place-items-center rounded-lg bg-primary text-xs font-bold text-primary-foreground"
          aria-hidden="true"
        >
          GS
        </span>
        <span class="text-[17px] leading-6 font-bold text-primary">GSCode</span>
        <span class="hidden border-l pl-2.5 text-xs text-muted-foreground md:inline">
          운영 관리
        </span>
      </RouterLink>
      <RouterLink
        :to="{ name: 'notifications' }"
        :aria-label="bellLabel"
        :title="bellLabel"
        class="relative ml-auto grid size-10 place-items-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground"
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
        :class="
          cn(
            'relative flex h-11 flex-none items-center gap-2 rounded-lg px-3 font-medium whitespace-nowrap text-sidebar-foreground hover:bg-muted',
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
        {{ item.label }}
      </RouterLink>
    </nav>

    <main
      class="flex w-full max-w-[1320px] min-w-0 flex-col gap-6 px-4 pt-5 pb-12 md:px-10 md:pt-8 md:pb-16"
    >
      <RouterView />
    </main>
  </div>
</template>
