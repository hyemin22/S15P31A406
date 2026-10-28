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
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import PageHeader from '@/components/common/PageHeader.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 내 알림(NOTI-01~03). 운영 관리 알림의 링크는 관리자 전용 화면이라 걸지 않고,
// 포털 안의 화면(예: '/apps/3')을 가리키는 알림만 그 화면으로 이동합니다.
const PAGE_SIZE = 20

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

/** 포털 안의 화면을 가리키면 그 경로를, 아니면 null을 돌려줍니다. */
function portalPath(url: string | null): string | null {
  if (!url?.startsWith('/') || url.startsWith('//')) return null
  const target = router.resolve(url)
  return target.name && target.name !== 'not-found' ? target.fullPath : null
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

/** 알림을 읽음으로 바꾸고, 포털 화면을 가리키면 그 화면으로 이동합니다. */
async function openNotification(item: NotificationItem) {
  if (item.checkedAt === null) {
    try {
      await markNotificationRead(item.notificationId)
    } catch {
      error.value = '읽음으로 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요.'
    }
  }
  const path = portalPath(item.url)
  if (path && path !== route.fullPath) {
    void refreshUnreadCount()
    await router.push(path)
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
      <p class="text-caption text-muted-foreground">
        읽지 않은 알림 {{ unreadCount }}개 · 내 앱의 장애·비활성·중지 같은 운영 알림을 모아 봅니다.
      </p>
    </template>
    <template #actions>
      <Button variant="outline" :disabled="markingAll || unreadCount === 0" @click="markAllRead">
        모두 읽음
      </Button>
    </template>
  </PageHeader>

  <SectionCard title="내 알림" body-class="gap-0 p-0">
    <template #actions>
      <div class="flex gap-1" role="group" aria-label="알림 필터">
        <Button
          size="sm"
          :variant="unreadOnly ? 'ghost' : 'secondary'"
          :aria-pressed="!unreadOnly"
          @click="changeQuery({ unreadOnly: false, page: 1 })"
        >
          전체
        </Button>
        <Button
          size="sm"
          :variant="unreadOnly ? 'secondary' : 'ghost'"
          :aria-pressed="unreadOnly"
          @click="changeQuery({ unreadOnly: true, page: 1 })"
        >
          읽지 않음
        </Button>
      </div>
    </template>

    <p v-if="error" role="alert" class="border-b px-6 py-3 text-caption text-destructive">
      {{ error }}
    </p>

    <Table :aria-busy="loading">
      <TableHeader>
        <TableRow>
          <TableHead class="w-24">상태</TableHead>
          <TableHead>알림</TableHead>
          <TableHead class="w-36">받은 시각</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody :class="cn('transition-opacity', loading && loaded && 'opacity-60')">
        <SkeletonTableRows v-if="!loaded" :columns="3" label="알림을 불러오는 중" />
        <TableEmpty v-else-if="!loading && items.length === 0" :colspan="3">
          {{ unreadOnly ? '읽지 않은 알림이 없습니다.' : '알림이 없습니다.' }}
        </TableEmpty>
        <TableRow v-for="item in items" :key="item.notificationId">
          <TableCell>
            <StatusBadge :tone="item.checkedAt === null ? 'info' : 'neutral'">
              {{ item.checkedAt === null ? '안 읽음' : '읽음' }}
            </StatusBadge>
          </TableCell>
          <TableCell class="whitespace-normal">
            <button
              type="button"
              :class="
                cn(
                  'flex w-full flex-col items-start gap-0.5 text-left',
                  portalPath(item.url) && 'hover:underline',
                  item.checkedAt === null ? 'font-bold' : 'text-muted-foreground',
                )
              "
              @click="openNotification(item)"
            >
              <span>{{ item.title }}</span>
              <span class="text-caption font-normal text-muted-foreground">{{ item.content }}</span>
            </button>
          </TableCell>
          <TableCell class="text-muted-foreground">
            {{ item.createdAt ? formatDateTime(item.createdAt) : '—' }}
          </TableCell>
        </TableRow>
      </TableBody>
    </Table>

    <div v-if="totalPages > 1" class="flex items-center justify-end gap-2 border-t px-6 py-3">
      <Button
        size="sm"
        variant="outline"
        :disabled="page <= 1"
        @click="changeQuery({ page: page - 1 })"
      >
        이전
      </Button>
      <span class="text-caption text-muted-foreground">{{ page }} / {{ totalPages }}</span>
      <Button
        size="sm"
        variant="outline"
        :disabled="page >= totalPages"
        @click="changeQuery({ page: page + 1 })"
      >
        다음
      </Button>
    </div>
  </SectionCard>
</template>
