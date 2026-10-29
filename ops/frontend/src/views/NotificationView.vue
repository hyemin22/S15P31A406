<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, NETWORK_ERROR_STATUS } from '@/api/client'
import { searchMembers, type MemberSearchItem } from '@/api/member'
import { loadProfile } from '@/auth/account'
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
import { XIcon } from '@lucide/vue'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import ListPagination from '@/components/common/ListPagination.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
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
/** 처음 한 번 읽기 전에는 스켈레톤을, 그 뒤로는 다시 읽는 동안 지난 목록을 흐리게 보여 줍니다. */
const loaded = ref(false)
const listError = ref<string | null>(null)
/** 읽음 처리·모두 읽음의 실패. 뒤이어 목록을 다시 불러와도 지우지 않고, 다음 동작을 시작할 때 지웁니다. */
const actionError = ref<string | null>(null)
const markingAll = ref(false)

const totalPages = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

/** 보내는 중인 범위. 'ALL'은 전체 보내기, 채널 이름은 그 채널만 보내기입니다. */
const sending = ref<'ALL' | TestChannel | null>(null)
/** 채널별 마지막 테스트 결과. 아직 보내지 않은 채널은 없습니다. */
const testResults = ref<Record<string, ChannelResult>>({})
const testError = ref<string | null>(null)
/** 마지막 테스트 알림을 받은 회원 이름. 결과 표의 "보냄"에 누구에게 보냈는지 붙입니다. */
const testRecipientName = ref<string | null>(null)

// 테스트 알림의 받는 사람(NOTI-04 memberId). null이면 나에게 보냅니다.
// 다른 회원은 대화상자에서 회원 검색(OPS-13)으로 찾고(담당 현업자 변경과 같은 방식), 퇴사자는 나오지 않습니다.
const recipient = ref<MemberSearchItem | null>(null)
const recipientDialogOpen = ref(false)
const recipientKeyword = ref('')
const recipientCandidates = ref<MemberSearchItem[] | null>(null)
const recipientSearching = ref(false)
const recipientSearchError = ref<string | null>(null)
/** 대화상자에서 고른 회원. "이 회원에게 보내기로"를 눌러야 받는 사람이 됩니다. */
const pickedRecipientId = ref<number | null>(null)
/** 내 사번. 받는 사람이 나일 때 "나 · 사번"으로 보여 줍니다. 로컬 모드처럼 모르면 "나"만 보여 줍니다. */
const myEmployeeNo = ref<string | null>(null)
void loadProfile().then((profile) => (myEmployeeNo.value = profile?.employeeNo ?? null))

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
    loaded.value = true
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
  actionError.value = null
  if (item.checkedAt === null) {
    try {
      await markNotificationRead(item.notificationId)
    } catch (error) {
      actionError.value = errorMessage(error)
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
  actionError.value = null
  markingAll.value = true
  try {
    await markAllNotificationsRead()
  } catch (error) {
    actionError.value = errorMessage(error)
  } finally {
    markingAll.value = false
  }
  await afterChange()
}

function setRecipientDialog(open: boolean) {
  recipientDialogOpen.value = open
  if (open) {
    recipientKeyword.value = ''
    recipientCandidates.value = null
    recipientSearchError.value = null
    pickedRecipientId.value = null
  }
}

async function searchRecipients() {
  const keyword = recipientKeyword.value.trim()
  if (!keyword) {
    recipientSearchError.value = '이름이나 사번을 입력하세요.'
    return
  }
  recipientSearching.value = true
  recipientSearchError.value = null
  try {
    recipientCandidates.value = await searchMembers(keyword)
    pickedRecipientId.value = null
  } catch (error) {
    recipientCandidates.value = null
    recipientSearchError.value = errorMessage(error)
  } finally {
    recipientSearching.value = false
  }
}

function confirmRecipient() {
  const picked = recipientCandidates.value?.find((m) => m.memberId === pickedRecipientId.value)
  if (!picked) return
  recipient.value = picked
  recipientDialogOpen.value = false
}

async function sendTest(channel?: TestChannel) {
  sending.value = channel ?? 'ALL'
  testError.value = null
  const to = recipient.value
  try {
    const result = await sendTestNotification(channel, to?.memberId)
    // 받는 사람이 바뀌면 이전 결과는 다른 사람에게 보낸 것이므로 지웁니다.
    if (testRecipientName.value !== result.recipient.name) testResults.value = {}
    testRecipientName.value = result.recipient.name
    for (const each of result.channels) testResults.value[each.channel] = each
    // 나에게 플랫폼 알림을 남긴 경우(전체·플랫폼만)에만 목록과 배지를 다시 불러옵니다. 다른 회원의 알림은 내 목록에 없습니다.
    if (!to && (!channel || channel === 'PLATFORM')) await afterChange()
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'memberId') : undefined
    if (field) {
      testError.value = `${to?.name ?? '받는 사람'}에게 보낼 수 없습니다. ${field.reason}`
    } else if (error instanceof ApiError && error.status === 403) {
      testError.value = '관리자만 테스트 알림을 보낼 수 있습니다.'
    } else {
      testError.value = errorMessage(error)
    }
  } finally {
    sending.value = null
  }
}

function channelLabel(channel: string): string {
  return CHANNEL_LABEL[channel] ?? channel
}

/** 결과 배지 글자. 보냈으면 누구에게 보냈는지 붙입니다. */
function resultLabel(result: ChannelResult): string {
  const label = CHANNEL_STATUS[result.status].label
  return result.status === 'SENT' && testRecipientName.value
    ? `${label} · ${testRecipientName.value}`
    : label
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
        읽지 않은 알림 {{ unreadCount }}개 · 장애·중단·비활성 같은 운영 알림을 모아 봅니다.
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

    <p v-if="actionError" role="alert" class="border-b px-6 py-3 text-caption text-danger">
      {{ actionError }}
    </p>
    <p v-if="listError" role="alert" class="border-b px-6 py-3 text-caption text-danger">
      {{ listError }}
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

    <!-- 마지막 쪽의 알림을 모두 읽어 쪽이 줄어도 돌아갈 수 있게 공통 쪽 이동을 씁니다. -->
    <ListPagination
      class="justify-end border-t px-6 py-3 text-caption"
      :page="page"
      :page-count="totalPages"
      :disabled="loading"
      @change="(next) => changeQuery({ page: next })"
    />
  </SectionCard>

  <SectionCard title="알림 채널 확인">
    <p class="text-caption text-muted-foreground">
      테스트 알림으로 플랫폼 알림·Teams·Outlook 연동을 확인합니다. Teams·Outlook만 보내면 플랫폼
      알림은 남기지 않고, 관리자만 보낼 수 있습니다.
    </p>
    <!-- 받는 사람과 전체 보내기를 한 줄에 둬서, 누구에게 가는지 보면서 보냅니다. -->
    <div class="flex flex-wrap items-center gap-2 rounded-lg border bg-muted/40 px-3 py-2.5">
      <span class="font-bold">받는 사람</span>
      <span
        v-if="recipient"
        class="inline-flex items-center gap-1 rounded-full border bg-background py-0.5 pr-1 pl-3 font-bold"
      >
        {{ recipient.name }} · {{ recipient.employeeNo }}
        <Button
          variant="ghost"
          size="icon"
          class="size-6 rounded-full"
          aria-label="받는 사람을 나로 되돌리기"
          :disabled="sending !== null"
          @click="recipient = null"
        >
          <XIcon class="size-3.5" />
        </Button>
      </span>
      <span v-else class="rounded-full border bg-background px-3 py-1 font-bold">
        {{ myEmployeeNo ? `나 · ${myEmployeeNo}` : '나' }}
      </span>
      <Dialog :open="recipientDialogOpen" @update:open="setRecipientDialog">
        <DialogTrigger as-child>
          <Button variant="outline" size="sm" :disabled="sending !== null">
            {{ recipient ? '바꾸기' : '다른 회원 고르기' }}
          </Button>
        </DialogTrigger>
        <DialogContent class="sm:max-w-[500px]">
          <DialogHeader>
            <DialogTitle class="text-lg font-bold">받는 사람 고르기</DialogTitle>
            <DialogDescription>
              고른 회원의 알림함과 메일로 테스트 알림이 갑니다. 퇴사자는 나오지 않습니다.
            </DialogDescription>
          </DialogHeader>
          <form class="flex gap-2" @submit.prevent="searchRecipients">
            <Input
              id="recipient-keyword"
              v-model="recipientKeyword"
              aria-label="받는 사람 검색어"
              placeholder="이름 또는 사번"
            />
            <Button type="submit" variant="secondary" :disabled="recipientSearching">
              {{ recipientSearching ? '찾는 중…' : '검색' }}
            </Button>
          </form>
          <p v-if="recipientSearchError" class="text-caption text-danger" role="alert">
            {{ recipientSearchError }}
          </p>
          <p
            v-else-if="recipientCandidates && recipientCandidates.length === 0"
            class="text-caption text-muted-foreground"
          >
            찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
          </p>
          <ul
            v-else-if="recipientCandidates"
            class="flex max-h-64 flex-col gap-1.5 overflow-y-auto"
            aria-label="받는 사람 후보"
          >
            <li v-for="member in recipientCandidates" :key="member.memberId">
              <Button
                variant="outline"
                :aria-pressed="pickedRecipientId === member.memberId"
                :class="
                  cn(
                    'h-auto w-full justify-between py-2',
                    pickedRecipientId === member.memberId && 'ring-2 ring-brand',
                  )
                "
                @click="pickedRecipientId = member.memberId"
              >
                <span>{{ member.name }} · {{ member.employeeNo }}</span>
                <span
                  v-if="pickedRecipientId === member.memberId"
                  class="text-caption text-muted-foreground"
                >
                  선택됨
                </span>
              </Button>
            </li>
          </ul>
          <DialogFooter>
            <Button variant="secondary" @click="setRecipientDialog(false)">취소</Button>
            <Button :disabled="pickedRecipientId === null" @click="confirmRecipient">
              이 회원에게 보내기로
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
      <StatusBadge v-if="recipient" tone="warning">이 회원의 알림함·메일로 갑니다</StatusBadge>
      <Button class="ml-auto" :disabled="sending !== null" @click="sendTest()">
        {{ sending === 'ALL' ? '보내는 중…' : '전체 알림 보내기' }}
      </Button>
    </div>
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
              {{ resultLabel(row.result) }}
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
              {{ sending === row.channel ? '보내는 중…' : `${channelLabel(row.channel)}만` }}
            </Button>
          </TableCell>
        </TableRow>
      </TableBody>
    </Table>
  </SectionCard>
</template>
