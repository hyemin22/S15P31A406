<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  getNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  type NotificationItem,
} from '@/api/notification'
import { useUnreadNotifications } from '@/components/layout/unreadNotifications'
import { formatDateTime } from '@/lib/format'
import { moveToOps, opsUrl } from '@/router/movedToOps'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 내 알림(NOTI-01~03). 알림 링크는 포털 안의 화면(예: '/apps/3')이면 포털 안에서, 운영 관리 화면(예: '/services/12')이면
// 운영 관리 주소(VITE_OPS_URL)로 같은 탭에서, https 주소면 새 탭으로 엽니다. 운영 관리 화면의 권한은 운영 관리가 확인합니다.
const PAGE_SIZE = 20

/** 운영 관리 화면 경로(ops/frontend/src/router/index.ts). 운영 관리의 '/apps' · '/notifications'는 포털 경로가 먼저입니다. */
const OPS_PATHS = [
  /^\/services(\/inactive|\/\d+)?$/,
  /^\/notifications\/send$/,
  /^\/users$/,
  /^\/data-sources$/,
  /^\/templates$/,
  /^\/rules$/,
]

type NotificationLink =
  | { kind: 'portal'; path: string }
  | { kind: 'ops'; path: string }
  | { kind: 'external'; url: string }

const COLUMNS: XTableColumn[] = [
  { key: 'status', label: '상태', width: '96px' },
  { key: 'title', label: '알림' },
  { key: 'createdAt', label: '받은 시각', width: '144px' },
]

const FILTERS = [
  { value: false, text: '전체' },
  { value: true, text: '읽지 않음' },
]

const route = useRoute()
const router = useRouter()
const { refreshUnreadCount } = useUnreadNotifications()

// 필터와 페이지는 새로고침해도 남도록 라우트 쿼리에 둡니다.
const unreadOnly = computed(() => route.query.unreadOnly === 'true')
const page = computed(() => {
  const value = Number(route.query.page)
  return Number.isInteger(value) && value > 0 ? value : 1
})

const items = ref<NotificationItem[]>([])
const totalCount = ref(0)
const unreadCount = ref(0)
const loading = ref(false)
/** 처음 한 번 읽기 전에는 스켈레톤을, 그 뒤로는 다시 읽는 동안 지난 목록을 흐리게 보여 줍니다. */
const loaded = ref(false)
const error = ref('')
const markingAll = ref(false)

const totalPages = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

/** 알림 링크를 열 곳을 돌려줍니다. 열 수 없는 주소(http · javascript: 같은 다른 스킴, '//'로 시작, 모르는 경로)는 null입니다. */
function notificationLink(url: string | null): NotificationLink | null {
  if (url?.startsWith('https://')) {
    try {
      return { kind: 'external', url: new URL(url).href }
    } catch {
      return null
    }
  }
  if (!url?.startsWith('/') || url.startsWith('//')) return null
  const target = router.resolve(url)
  if (target.name && target.name !== 'not-found') return { kind: 'portal', path: target.fullPath }
  const pathname = url.split(/[?#]/, 1)[0] ?? ''
  if (!OPS_PATHS.some((pattern) => pattern.test(pathname)) || !opsUrl(url)) return null
  return { kind: 'ops', path: url }
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await getNotifications({
      unreadOnly: unreadOnly.value,
      page: page.value,
      size: PAGE_SIZE,
    })
    items.value = result.data
    totalCount.value = result.totalCount
    unreadCount.value = result.unreadCount
  } catch {
    items.value = []
    totalCount.value = 0
    error.value = '알림을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.'
  } finally {
    loading.value = false
    loaded.value = true
  }
}

watch(() => route.query, load, { immediate: true })

function changeQuery(next: { unreadOnly?: boolean; page?: number }) {
  void router.push({
    query: {
      unreadOnly: String(next.unreadOnly ?? unreadOnly.value),
      page: String(next.page ?? page.value),
    },
  })
}

async function reload() {
  await load()
  await refreshUnreadCount()
}

/** 알림을 읽음으로 바꾸고, 링크가 있으면 연결된 화면을 엽니다. */
async function openNotification(item: NotificationItem) {
  const link = notificationLink(item.url)
  // 새 탭은 클릭에 이어서 바로 열어야 팝업 차단에 걸리지 않으므로 읽음 처리보다 먼저 엽니다.
  if (link?.kind === 'external') window.open(link.url, '_blank', 'noopener')
  if (item.checkedAt === null) {
    try {
      await markNotificationRead(item.notificationId)
    } catch {
      error.value = '읽음으로 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요.'
    }
  }
  if (link?.kind === 'ops' && !moveToOps(link.path)) return
  if (link?.kind === 'portal' && link.path !== route.fullPath) {
    void refreshUnreadCount()
    await router.push(link.path)
    return
  }
  await reload()
}

async function markAllRead() {
  markingAll.value = true
  try {
    await markAllNotificationsRead()
  } catch {
    error.value = '모두 읽음으로 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요.'
  } finally {
    markingAll.value = false
  }
  await reload()
}
</script>

<template>
  <PageHeader title="알림">
    <template #description>
      <p class="notifications__caption">
        읽지 않은 알림 {{ unreadCount }}개 · 내 앱의 장애·비활성·중지 같은 운영 알림을 모아 봅니다.
      </p>
    </template>
    <template #actions>
      <x-button text="모두 읽음" :disabled="markingAll || unreadCount === 0" @click="markAllRead" />
    </template>
  </PageHeader>

  <SectionCard title="내 알림">
    <template #actions>
      <x-segment-button
        :model-value="unreadOnly"
        :items="FILTERS"
        label="알림 필터"
        @change="changeQuery({ unreadOnly: $event === true, page: 1 })"
      />
    </template>

    <p v-if="error" role="alert" class="notifications__error">
      {{ error }}
    </p>

    <x-action-bar v-if="loaded" :total="totalCount" />
    <span v-else role="status" class="sr-only">알림을 불러오는 중</span>
    <x-table
      :columns="COLUMNS"
      :rows="items"
      row-key="notificationId"
      :loading="!loaded"
      :class="{ 'notifications__table--reloading': loading && loaded }"
      :aria-busy="loading || undefined"
    >
      <template #empty>
        {{ loading ? '' : unreadOnly ? '읽지 않은 알림이 없습니다.' : '알림이 없습니다.' }}
      </template>
      <template #cell-status="{ row }">
        <StatusBadge :tone="row.checkedAt === null ? 'info' : 'neutral'">
          {{ row.checkedAt === null ? '안 읽음' : '읽음' }}
        </StatusBadge>
      </template>
      <template #cell-title="{ row }">
        <button
          type="button"
          class="notifications__open"
          :class="{
            'notifications__open--link': notificationLink(row.url),
            'notifications__open--unread': row.checkedAt === null,
          }"
          @click="openNotification(row)"
        >
          <span>{{ row.title }}</span>
          <span class="notifications__content">{{ row.content }}</span>
        </button>
      </template>
      <template #cell-createdAt="{ row }">
        <span class="notifications__time">
          {{ row.createdAt ? formatDateTime(row.createdAt) : '—' }}
        </span>
      </template>
    </x-table>

    <x-pagination
      v-if="totalPages > 1"
      class="notifications__pagination"
      :pagination="{ totalCount, totalPages, pageIndex: page, pageSize: PAGE_SIZE }"
      @move="changeQuery({ page: $event })"
    />
  </SectionCard>
</template>

<style scoped>
.notifications__caption {
  color: var(--x-color-fg-secondary);
}
.notifications__error {
  color: var(--x-color-fg-error);
}
.notifications__table--reloading {
  opacity: 0.6;
  transition: opacity 0.15s;
}
.notifications__open {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-2xs);
  width: 100%;
  padding: 0;
  border: 0;
  background: none;
  color: var(--x-color-fg-secondary);
  text-align: left;
  cursor: pointer;
}
.notifications__open--unread {
  color: var(--x-color-fg-base);
  font-weight: 700;
}
.notifications__open--link:hover > span:first-child {
  text-decoration: underline;
}
.notifications__open:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.notifications__content {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  font-weight: 400;
  line-height: 18px;
}
.notifications__time {
  color: var(--x-color-fg-secondary);
  white-space: nowrap;
}
.notifications__pagination {
  align-self: center;
}
</style>
