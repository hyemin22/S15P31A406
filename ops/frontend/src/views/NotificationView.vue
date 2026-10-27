<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, NETWORK_ERROR_STATUS } from '@/api/client'
import type {
  ChannelResult,
  ChannelStatus,
  NotificationItem,
  TestChannel,
} from '@/api/notification'
import {
  getNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  sendTestNotification,
} from '@/api/notification'
import { useUnreadNotificationCount } from '@/composables/useUnreadNotificationCount'
import { formatMonthDayTime } from '@/lib/format'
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
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

const PAGE_SIZE = 20

const CHANNEL_LABEL: Record<string, string> = {
  PLATFORM: '플랫폼 알림',
  TEAMS: 'Teams',
  OUTLOOK: 'Outlook',
}

const CHANNEL_STATUS: Record<ChannelStatus, { label: string; tone: StatusTone }> = {
  SENT: { label: '보냄', tone: 'success' },
  FAILED: { label: '실패', tone: 'danger' },
  DISABLED: { label: '설정 안 됨', tone: 'neutral' },
}

// 알림 채널 확인 표의 줄입니다. 보내기 전에도 모두 보여 주고, 채널마다 따로 보낼 수 있습니다.
const TEST_CHANNELS: TestChannel[] = ['PLATFORM', 'TEAMS', 'OUTLOOK']

const route = useRoute()
const router = useRouter()
const { refreshUnreadCount } = useUnreadNotificationCount()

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
const listError = ref<string | null>(null)
const markingAll = ref(false)

const totalPages = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

/** 보내는 중인 범위. 'ALL'은 전체 보내기, 채널 이름은 그 채널만 보내기입니다. */
const sending = ref<'ALL' | TestChannel | null>(null)
/** 채널별 마지막 테스트 결과. 아직 보내지 않은 채널은 없습니다. */
const testResults = ref<Record<string, ChannelResult>>({})
const testError = ref<string | null>(null)

const testRows = computed(() =>
  TEST_CHANNELS.map((channel) => ({ channel, result: testResults.value[channel] ?? null })),
)

/** api.md §3의 상태 코드별 안내 문구 */
function errorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) return '알 수 없는 오류가 발생했습니다.'
  if (error.status === 401) return '로그인이 필요합니다.'
  if (error.status === 403) return '권한이 없습니다.'
  if (error.status === 404) return '알림을 찾을 수 없습니다. 목록을 다시 불러옵니다.'
  if (error.status === NETWORK_ERROR_STATUS || error.status >= 500) {
    const trace = error.traceId ? ` (문의 코드: ${error.traceId})` : ''
    return `잠시 후 다시 시도해 주세요.${trace}`
  }
  return error.message
}

async function loadNotifications() {
  loading.value = true
  listError.value = null
  try {
    const result = await getNotifications({
      unreadOnly: unreadOnly.value,
      page: page.value,
      size: PAGE_SIZE,
    })
    items.value = result.items
    totalCount.value = result.totalCount
    unreadCount.value = result.unreadCount
  } catch (error) {
    items.value = []
    totalCount.value = 0
    listError.value = errorMessage(error)
  } finally {
    loading.value = false
  }
}

watch(() => route.query, loadNotifications, { immediate: true })

function changeQuery(next: { unreadOnly?: boolean; page?: number }) {
  void router.push({
    query: {
      unreadOnly: String(next.unreadOnly ?? unreadOnly.value),
      page: String(next.page ?? page.value),
    },
  })
}

/** 운영 관리 화면 안의 경로인지입니다. 공개 심사 결과 알림은 배포 포털 경로('/apps/3')를 가리킵니다. */
function isOpsPath(url: string): boolean {
  return url.startsWith('/') && !url.startsWith('//') && router.resolve(url).matched.length > 0
}

async function afterChange() {
  await loadNotifications()
  await refreshUnreadCount()
}

/**
 * 알림을 읽음으로 바꾸고, 링크가 다른 운영 관리 화면이면 그 화면으로 이동합니다.
 * 링크가 지금 화면(예: 테스트 알림의 '/notifications')이거나 운영 관리에 없는 화면(예: 배포 포털 앱 상세 '/apps/3')이면
 * 이동하지 않고 목록을 다시 불러옵니다.
 */
async function openNotification(item: NotificationItem) {
  if (item.checkedAt === null) {
    try {
      await markNotificationRead(item.notificationId)
    } catch (error) {
      listError.value = errorMessage(error)
    }
  }
  if (item.url && item.url !== route.path && isOpsPath(item.url)) {
    void refreshUnreadCount()
    await router.push(item.url)
    return
  }
  await afterChange()
}

async function markAllRead() {
  markingAll.value = true
  try {
    await markAllNotificationsRead()
  } catch (error) {
    listError.value = errorMessage(error)
  } finally {
    markingAll.value = false
  }
  await afterChange()
}

async function sendTest(channel?: TestChannel) {
  sending.value = channel ?? 'ALL'
  testError.value = null
  try {
    const result = await sendTestNotification(channel)
    for (const each of result.channels) testResults.value[each.channel] = each
    // 플랫폼 알림을 남긴 경우(전체·플랫폼만)에만 목록과 배지를 다시 불러옵니다.
    if (!channel || channel === 'PLATFORM') await afterChange()
  } catch (error) {
    testError.value =
      error instanceof ApiError && error.status === 403
        ? '관리자만 테스트 알림을 보낼 수 있습니다.'
        : errorMessage(error)
  } finally {
    sending.value = null
  }
}

function channelLabel(channel: string): string {
  return CHANNEL_LABEL[channel] ?? channel
}

function channelDetail(result: ChannelResult): string {
  if (result.status === 'DISABLED') return '연동 설정(webhook URL)이 없어 보내지 않았습니다.'
  return result.detail ?? ''
}
</script>

<template>
  <PageHeader title="알림">
    <template #description>
      <p class="text-caption text-muted-foreground">
        읽지 않은 알림 {{ unreadCount }}개 · 장애·비활성·중지 같은 운영 알림을 모아 봅니다.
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

    <p v-if="listError" role="alert" class="border-b px-6 py-3 text-caption text-danger">
      {{ listError }}
    </p>

    <Table>
      <TableHeader>
        <TableRow>
          <TableHead class="w-24">상태</TableHead>
          <TableHead>알림</TableHead>
          <TableHead class="w-36">받은 시각</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableEmpty v-if="!loading && items.length === 0" :colspan="3">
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
                  'flex w-full flex-col items-start gap-0.5 text-left hover:underline',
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
            {{ item.createdAt ? formatMonthDayTime(item.createdAt) : '—' }}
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

  <SectionCard title="알림 채널 확인">
    <template #actions>
      <Button :disabled="sending !== null" @click="sendTest()">
        {{ sending === 'ALL' ? '보내는 중…' : '전체 알림 보내기' }}
      </Button>
    </template>
    <p class="text-caption text-muted-foreground">
      나에게 테스트 알림을 보내 플랫폼 알림, Teams 게시, Outlook 메일이 되는지 확인합니다. 채널마다
      따로 보낼 수 있고, Teams·Outlook만 보내면 플랫폼 알림은 남기지 않습니다. 관리자만 보낼 수
      있습니다.
    </p>
    <p v-if="testError" role="alert" class="text-caption text-danger">{{ testError }}</p>
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead class="w-36">채널</TableHead>
          <TableHead class="w-32">결과</TableHead>
          <TableHead>내용</TableHead>
          <TableHead class="w-40 text-right">따로 보내기</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow v-for="row in testRows" :key="row.channel">
          <TableCell>{{ channelLabel(row.channel) }}</TableCell>
          <TableCell>
            <StatusBadge v-if="row.result" :tone="CHANNEL_STATUS[row.result.status].tone">
              {{ CHANNEL_STATUS[row.result.status].label }}
            </StatusBadge>
            <span v-else class="text-muted-foreground">보내기 전</span>
          </TableCell>
          <TableCell class="whitespace-normal text-muted-foreground">
            {{ row.result ? channelDetail(row.result) : '' }}
          </TableCell>
          <TableCell class="text-right">
            <Button
              variant="outline"
              size="sm"
              :disabled="sending !== null"
              @click="sendTest(row.channel)"
            >
              {{ sending === row.channel ? '보내는 중…' : `${channelLabel(row.channel)}만 보내기` }}
            </Button>
          </TableCell>
        </TableRow>
      </TableBody>
    </Table>
  </SectionCard>
</template>
