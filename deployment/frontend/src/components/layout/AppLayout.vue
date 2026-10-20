<script setup lang="ts">
import type { Component } from 'vue'
import { RouterLink, RouterView, useRoute } from 'vue-router'
import { ClipboardCheckIcon, DatabaseIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'

interface NavItem {
  label: string
  to: string
  icon: Component
  /** 이 메뉴를 현재 위치로 표시할 라우트 이름 */
  routeNames: string[]
}

interface NavGroup {
  label: string
  items: NavItem[]
}

// 화면을 만들면서 메뉴를 하나씩 더합니다(대시보드 · 앱 스토어 · 배포관리 · 가이드 · 설정).
const NAV_GROUPS: NavGroup[] = [
  {
    label: '운영',
    items: [
      {
        label: '배포 승인',
        to: '/approvals',
        icon: ClipboardCheckIcon,
        routeNames: ['approval-list', 'approval-review'],
      },
    ],
  },
  {
    label: '설정',
    items: [
      {
        label: '데이터 소스',
        to: '/admin/data-sources',
        icon: DatabaseIcon,
        routeNames: ['data-source-admin'],
      },
    ],
  },
]

const route = useRoute()

function isActive(item: NavItem): boolean {
  return typeof route.name === 'string' && item.routeNames.includes(route.name)
}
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
          GS칼텍스 개발 플랫폼
        </span>
      </RouterLink>
    </header>

    <nav
      aria-label="주 메뉴"
      class="flex gap-0.5 overflow-x-auto border-b bg-sidebar p-2 md:sticky md:top-[59px] md:h-[calc(100vh-59px)] md:flex-col md:self-start md:border-r md:border-b-0 md:px-3 md:pt-3 md:pb-4"
    >
      <template v-for="group in NAV_GROUPS" :key="group.label">
        <div
          class="hidden px-3 pt-4 pb-1 text-xs leading-[18px] font-medium text-muted-foreground md:block"
        >
          {{ group.label }}
        </div>
        <RouterLink
          v-for="item in group.items"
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
      </template>
    </nav>

    <main
      class="flex w-full max-w-[1320px] min-w-0 flex-col gap-6 px-4 pt-5 pb-12 md:px-10 md:pt-8 md:pb-16"
    >
      <RouterView />
    </main>
  </div>
</template>
