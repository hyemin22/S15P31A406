<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, ref, watch, type Component } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import {
  BellIcon,
  BotIcon,
  ClipboardCheckIcon,
  DatabaseIcon,
  EllipsisIcon,
  LayoutDashboardIcon,
  LayoutGridIcon,
  StoreIcon,
  LogOut,
  UserRound,
} from '@lucide/vue'
import { cn } from '@/lib/utils'
import { getSession } from '@/auth/runtime'
import { Button } from '@/components/ui/button'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import { roleLabels, type UserRole } from '@/api/roles'
import { APP_OWNER_VIEW_KEY, type AppDetailViewer } from './appOwnerView'
import GscLogo from './GscLogo.vue'
import { useUnreadNotifications } from './unreadNotifications'
import AppNavigation from './AppNavigation.vue'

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
  /** md 미만(아이콘만 보이는 가로 메뉴)에서는 「더 보기」 서브 메뉴로 묶습니다. */
  narrowMore?: boolean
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
        narrowMore: true,
        roles: ['ADMIN'],
      },
      {
        label: '데이터 소스',
        to: '/admin/data-sources',
        icon: DatabaseIcon,
        routeNames: ['data-source-admin'],
        narrowMore: true,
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
// 메뉴가 가장 많은 관리자도 360px 폭에서 가로 스크롤이 생기지 않도록, 덜 쓰는 관리 메뉴는 md 미만에서 「더 보기」로 묶습니다.
const narrowMoreItems = computed(() =>
  navigation.value.flatMap((group) => group.items.filter((item) => item.narrowMore)),
)
const narrowMoreActive = computed(() => narrowMoreItems.value.some(isActive))
/** 앱 상세가 알려 주는 보는 사람의 자리. 앱 상세는 판정 전에 어느 메뉴도 표시하지 않아 잘못 표시했다가 바뀌지 않게 합니다. */
const appViewer = ref<AppDetailViewer | null>(null)
provide(APP_OWNER_VIEW_KEY, (viewer) => {
  appViewer.value = viewer
})
const roleName = computed(() =>
  info.value?.roles.map((role) => roleLabels[role as UserRole] || role).join(', '),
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
        <GscLogo class="size-8" />
        <span class="text-[17px] leading-6 font-bold text-primary">GSCode</span>
        <span class="hidden border-l pl-2.5 text-xs text-muted-foreground md:inline">
          GS칼텍스 개발 플랫폼
        </span>
      </RouterLink>
      <div class="ml-auto flex min-w-0 items-center gap-3">
        <RouterLink
          v-if="available"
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
          :title="item.label"
          :class="
            cn(
              'relative flex h-11 w-11 flex-none items-center justify-center gap-2 rounded-lg font-medium whitespace-nowrap text-sidebar-foreground hover:bg-muted md:w-auto md:justify-start md:px-3',
              item.narrowMore && 'hidden md:flex',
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
               운영 관리(sm 기준)보다 메뉴가 많아 관리자는 글자를 다 보이려면 약 950px이 필요하므로 md를 기준으로 합니다. -->
          <span class="sr-only md:not-sr-only">{{ item.label }}</span>
        </RouterLink>
      </template>
      <DropdownMenu v-if="narrowMoreItems.length">
        <DropdownMenuTrigger
          title="더 보기"
          :class="
            cn(
              'flex h-11 w-11 flex-none items-center justify-center rounded-lg text-sidebar-foreground hover:bg-muted data-[state=open]:bg-muted md:hidden',
              narrowMoreActive &&
                'bg-sidebar-accent text-sidebar-accent-foreground hover:bg-sidebar-accent data-[state=open]:bg-sidebar-accent',
            )
          "
        >
          <EllipsisIcon
            :class="
              cn(
                'size-5',
                narrowMoreActive ? 'text-sidebar-accent-foreground' : 'text-muted-foreground',
              )
            "
            aria-hidden="true"
          />
          <span class="sr-only">더 보기</span>
        </DropdownMenuTrigger>
        <DropdownMenuContent class="w-56 max-w-[calc(100vw-1rem)]" aria-label="더 보기">
          <DropdownMenuItem
            v-for="item in narrowMoreItems"
            :key="item.to"
            as-child
            class="min-h-10 text-body"
          >
            <RouterLink :to="item.to" :aria-current="isActive(item) ? 'page' : undefined">
              <component :is="item.icon" aria-hidden="true" />
              {{ item.label }}
            </RouterLink>
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      <!-- 즐겨찾기 · 최근 방문은 모든 메뉴 뒤에 둡니다. -->
      <AppNavigation />
    </nav>

    <main
      :class="
        cn(
          'flex w-full min-w-0 flex-col',
          route.meta.appViewer
            ? 'min-h-[70dvh] md:h-[calc(100dvh-59px)] md:min-h-0'
            : 'max-w-[1320px] gap-6 px-4 pt-5 pb-12 md:px-10 md:pt-8 md:pb-16',
        )
      "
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
