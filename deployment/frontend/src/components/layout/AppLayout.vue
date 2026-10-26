<script setup lang="ts">
import { computed, provide, ref, type Component } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import {
  BotIcon,
  ClipboardCheckIcon,
  DatabaseIcon,
  LayoutDashboardIcon,
  LayoutGridIcon,
  StoreIcon,
  UsersRound,
  LogOut,
  UserRound,
} from '@lucide/vue'
import { cn } from '@/lib/utils'
import { getSession } from '@/auth/runtime'
import { Button } from '@/components/ui/button'
import { roleLabels, type UserRole } from '@/api/users'
import { APP_OWNER_VIEW_KEY, type AppDetailViewer } from './appOwnerView'

interface NavItem {
  label: string
  to: string
  icon: Component
  /** 이 메뉴를 현재 위치로 표시할 라우트 이름 */
  routeNames: string[]
  /** 보는 사람이 그 앱의 제작자일 때만 이 메뉴로 표시할 라우트 이름 */
  ownerRouteNames?: string[]
  /** 보는 사람이 그 앱의 제작자가 아닐 때만 이 메뉴로 표시할 라우트 이름 */
  visitorRouteNames?: string[]
  /** 관리자가 앱 관리 목록에서 들어왔을 때만 이 메뉴로 표시할 라우트 이름 */
  adminRouteNames?: string[]
  roles: string[]
}

interface NavGroup {
  /** 비우면 그룹 제목 없이 맨 위에 둡니다. */
  label: string
  items: NavItem[]
}

const ALL_ROLES = ['DEVELOPER', 'REVIEWER', 'ADMIN']

// 화면을 만들면서 메뉴를 하나씩 더합니다(대시보드 · 앱 스토어 · 배포관리 · 가이드 · 설정).
const NAV_GROUPS: NavGroup[] = [
  {
    label: '',
    items: [
      {
        label: '대시보드',
        to: '/dashboard',
        icon: LayoutDashboardIcon,
        // 배포관리 메뉴가 생기기 전까지 대시보드에서 들어가는 앱 만들기·배포 화면도 대시보드로 표시합니다.
        routeNames: [
          'dashboard',
          'project-repository',
          'project-transfer',
          'dev-deploy',
          'publish-request',
          'publish-request-status',
        ],
        // 제작자는 자기 앱 상세를 대시보드에서 관리하는 화면으로 봅니다.
        ownerRouteNames: ['app-detail'],
        roles: ALL_ROLES,
      },
      {
        label: '앱 스토어',
        to: '/apps',
        icon: StoreIcon,
        routeNames: ['app-store'],
        visitorRouteNames: ['app-detail'],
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
        icon: ClipboardCheckIcon,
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
        icon: BotIcon,
        routeNames: ['ai-connections'],
        roles: ALL_ROLES,
      },
      {
        label: '앱 관리',
        to: '/admin/apps',
        icon: LayoutGridIcon,
        routeNames: ['admin-apps'],
        adminRouteNames: ['app-detail'],
        roles: ['ADMIN'],
      },
      {
        label: '사용자 · 역할',
        to: '/admin/users',
        icon: UsersRound,
        routeNames: ['user-management'],
        roles: ['ADMIN'],
      },
      {
        label: '데이터 소스',
        to: '/admin/data-sources',
        icon: DatabaseIcon,
        routeNames: ['data-source-admin'],
        roles: ['ADMIN'],
      },
    ],
  },
]

const route = useRoute()
const router = useRouter()
const session = getSession()
const { info, busy, error } = session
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
const roleName = computed(() =>
  info.value?.roles.map((role) => roleLabels[role as UserRole] || role).join(', '),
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
        admin: item.adminRouteNames,
      }[appViewer.value]
    : undefined
  return item.routeNames.includes(route.name) || (viewerNames ?? []).includes(route.name)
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
      <div class="ml-auto flex min-w-0 items-center gap-3">
        <RouterLink
          to="/account"
          class="flex min-w-0 items-center gap-2 rounded-lg p-1 hover:bg-muted"
          aria-label="내 정보"
        >
          <span class="grid size-8 shrink-0 place-items-center rounded-lg bg-brand-soft text-brand"
            ><UserRound class="size-4"
          /></span>
          <span class="hidden min-w-0 text-sm sm:block"
            ><span class="block truncate font-semibold">{{ info?.name }}</span
            ><span class="block text-xs text-muted-foreground">{{ roleName }}</span></span
          >
        </RouterLink>
        <Button variant="ghost" size="sm" aria-label="로그아웃" :disabled="busy" @click="logout"
          ><LogOut aria-hidden="true" /><span class="hidden sm:inline">로그아웃</span></Button
        >
      </div>
    </header>

    <nav
      aria-label="주 메뉴"
      class="flex gap-0.5 overflow-x-auto border-b bg-sidebar p-2 md:sticky md:top-[59px] md:h-[calc(100vh-59px)] md:flex-col md:self-start md:border-r md:border-b-0 md:px-3 md:pt-3 md:pb-4"
    >
      <template v-for="group in navigation" :key="group.label">
        <div
          v-if="group.label"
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
      <p
        v-if="error"
        role="alert"
        class="rounded-lg border border-destructive/20 bg-destructive/5 p-3 text-sm text-destructive"
      >
        {{ error }}
      </p>
      <RouterView />
    </main>
  </div>
</template>
