<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { memberLabel } from '@/lib/member'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, NETWORK_ERROR_STATUS } from '@/api/client'
import { searchMembers, type MemberSearchItem } from '@/api/member'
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
import type { XTableColumn } from '@/components/x'
import ListPagination from '@/components/common/ListPagination.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

// 1080p 화면(100%)에서 내 알림과 알림 채널 확인이 스크롤 없이 함께 보이도록 5개씩 넘깁니다.
const PAGE_SIZE = 5

const CHANNEL_LABEL: Record<string, string> = {
  PLATFORM: '플랫폼 알림',
  TEAMS: 'Teams',
  OUTLOOK: 'Outlook',
}

const CHANNEL_STATUS: Record<ChannelStatus, { label: string; tone: StatusTone }> = {
  SENT: { label: '보냄', tone: 'success' },
  FAILED: { label: '실패', tone: 'danger' },
  DISABLED: { label: '설정 안 됨', tone: 'disabled' },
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

// 필터를 빠르게 바꾸거나 읽음 처리 직후 다시 불러올 때 늦게 온 이전 응답이 목록을 덮지 않게 마지막 요청만 반영합니다.
let loadSeq = 0

async function loadNotifications() {
  const seq = ++loadSeq
  loading.value = true
  listError.value = null
  try {
    const result = await getNotifications({
      unreadOnly: unreadOnly.value,
      page: page.value,
      size: PAGE_SIZE,
    })
    if (seq !== loadSeq) return
    items.value = result.items
    totalCount.value = result.totalCount
    unreadCount.value = result.unreadCount
  } catch (error) {
    if (seq !== loadSeq) return
    items.value = []
    totalCount.value = 0
    listError.value = errorMessage(error)
  } finally {
    if (seq === loadSeq) {
      loading.value = false
      loaded.value = true
    }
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
    recipientSearchError.value = '이름·사번·부서·이메일을 입력하세요.'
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

// 샘플 그리드처럼 알림 · 내용(긴 글)만 칸 왼쪽에, 나머지 짧은 값은 가운데 맞춥니다.
const NOTIFICATION_COLUMNS: XTableColumn[] = [
  { key: 'status', label: '상태', width: '96px', align: 'center' },
  { key: 'title', label: '알림' },
  { key: 'createdAt', label: '받은 시각', width: '144px', align: 'center', nowrap: true },
]

const TEST_COLUMNS: XTableColumn[] = [
  { key: 'channel', label: '채널', width: '144px', align: 'center' },
  { key: 'result', label: '결과', width: '128px', align: 'center' },
  { key: 'detail', label: '내용' },
  { key: 'send', label: '따로 보내기', width: '160px', align: 'center' },
]
</script>

<template>
  <PageHeader title="알림">
    <template #description>
      <p>읽지 않은 알림 {{ unreadCount }}개 · 장애·중단·비활성 같은 운영 알림을 모아 봅니다.</p>
    </template>
    <template #actions>
      <x-button text="모두 읽음" :disabled="markingAll || unreadCount === 0" @click="markAllRead" />
    </template>
  </PageHeader>

  <SectionCard title="내 알림">
    <template #actions>
      <x-box role="group" aria-label="알림 필터" auto-layout="row" contents-gap="xsmall">
        <x-button
          size="small"
          text="전체"
          :shape="unreadOnly ? 'borderless' : 'border'"
          :color="unreadOnly ? 'neutral' : 'primary'"
          :aria-pressed="!unreadOnly"
          @click="changeQuery({ unreadOnly: false, page: 1 })"
        />
        <x-button
          size="small"
          text="읽지 않음"
          :shape="unreadOnly ? 'border' : 'borderless'"
          :color="unreadOnly ? 'primary' : 'neutral'"
          :aria-pressed="unreadOnly"
          @click="changeQuery({ unreadOnly: true, page: 1 })"
        />
      </x-box>
    </template>

    <x-box contents-gap="small">
      <p v-if="actionError" role="alert" class="x-fc--error">{{ actionError }}</p>
      <p v-if="listError" role="alert" class="x-fc--error">{{ listError }}</p>
      <span v-if="!loaded" role="status" class="sr-only">알림을 불러오는 중</span>

      <x-table
        :columns="NOTIFICATION_COLUMNS"
        :rows="items"
        row-key="notificationId"
        :loading="!loaded"
        :aria-busy="loading"
        :class="{ 'notification-table--stale': loading && loaded }"
        grid
        caption="내 알림"
      >
        <template #cell-status="{ row }">
          <StatusBadge :tone="row.checkedAt === null ? 'primary' : 'disabled'">
            {{ row.checkedAt === null ? '안 읽음' : '읽음' }}
          </StatusBadge>
        </template>
        <template #cell-title="{ row }">
          <button
            type="button"
            class="notification-item"
            :class="row.checkedAt === null ? 'notification-item--unread' : 'x-fc--secondary'"
            @click="openNotification(row)"
          >
            <span>{{ row.title }}</span>
            <span class="notification-item__content x-fc--secondary">{{ row.content }}</span>
          </button>
        </template>
        <template #cell-createdAt="{ row }">
          <span class="x-fc--secondary">
            {{ row.createdAt ? formatMonthDayTime(row.createdAt) : '—' }}
          </span>
        </template>
        <template #empty>
          {{ unreadOnly ? '읽지 않은 알림이 없습니다.' : '알림이 없습니다.' }}
        </template>
      </x-table>
    </x-box>

    <!-- 마지막 쪽의 알림을 모두 읽어 쪽이 줄어도 돌아갈 수 있게 공통 쪽 이동을 씁니다. -->
    <x-box auto-layout="row" justify="center">
      <ListPagination
        :page="page"
        :page-count="totalPages"
        :disabled="loading"
        @change="(next) => changeQuery({ page: next })"
      />
    </x-box>
  </SectionCard>

  <SectionCard title="알림 채널 확인">
    <p class="x-fc--secondary">
      테스트 알림으로 플랫폼 알림·Teams·Outlook 연동을 확인합니다. Teams·Outlook만 보내면 플랫폼
      알림은 남기지 않고, 관리자만 보낼 수 있습니다.
    </p>
    <!-- 받는 사람과 전체 보내기를 한 줄에 둬서, 누구에게 가는지 보면서 보냅니다. -->
    <div class="recipient-bar">
      <span class="hp-fw--bold">받는 사람</span>
      <span v-if="recipient" class="recipient-bar__chip">
        {{ memberLabel(recipient) }} · {{ recipient.email }}
        <x-icon-button
          icon="x-close"
          shape="borderless"
          size="xsmall"
          rounded
          label="받는 사람을 나로 되돌리기"
          :disabled="sending !== null"
          @click="recipient = null"
        />
      </span>
      <span v-else class="recipient-bar__chip">나</span>
      <x-button
        size="small"
        :text="recipient ? '바꾸기' : '다른 회원 고르기'"
        :disabled="sending !== null"
        @click="setRecipientDialog(true)"
      />
      <StatusBadge v-if="recipient" tone="warning">이 회원의 알림함·메일로 갑니다</StatusBadge>
      <x-button
        class="recipient-bar__send"
        shape="solid"
        color="primary"
        :text="sending === 'ALL' ? '보내는 중…' : '전체 알림 보내기'"
        :disabled="sending !== null"
        @click="sendTest()"
      />
    </div>
    <p v-if="testError" role="alert" class="x-fc--error">{{ testError }}</p>
    <x-table
      :columns="TEST_COLUMNS"
      :rows="testRows"
      row-key="channel"
      grid
      caption="알림 채널 확인"
    >
      <template #cell-channel="{ row }">{{ channelLabel(row.channel) }}</template>
      <template #cell-result="{ row }">
        <StatusBadge
          v-if="row.result"
          :tone="CHANNEL_STATUS[row.result.status as ChannelStatus].tone"
        >
          {{ resultLabel(row.result) }}
        </StatusBadge>
        <span v-else class="x-fc--secondary">보내기 전</span>
      </template>
      <template #cell-detail="{ row }">
        <span class="x-fc--secondary">{{ row.result ? channelDetail(row.result) : '' }}</span>
      </template>
      <template #cell-send="{ row }">
        <x-button
          size="small"
          :text="sending === row.channel ? '보내는 중…' : `${channelLabel(row.channel)}만`"
          :disabled="sending !== null"
          @click="sendTest(row.channel)"
        />
      </template>
    </x-table>
  </SectionCard>

  <x-modal
    :open="recipientDialogOpen"
    title="받는 사람 고르기"
    size="small"
    @update:open="setRecipientDialog"
  >
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        고른 회원의 알림함과 메일로 테스트 알림이 갑니다. 퇴사자는 나오지 않습니다.
      </p>
      <form class="recipient-search" @submit.prevent="searchRecipients">
        <x-text-field
          id="recipient-keyword"
          v-model="recipientKeyword"
          class="hp-grow"
          aria-label="받는 사람 검색어"
          placeholder="이름·사번·부서·이메일"
        />
        <x-button
          type="submit"
          :text="recipientSearching ? '찾는 중…' : '검색'"
          :disabled="recipientSearching"
        />
      </form>
      <p v-if="recipientSearchError" class="x-fc--error" role="alert">
        {{ recipientSearchError }}
      </p>
      <p
        v-else-if="recipientCandidates && recipientCandidates.length === 0"
        class="x-fc--secondary"
      >
        찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
      </p>
      <ul v-else-if="recipientCandidates" class="recipient-list" aria-label="받는 사람 후보">
        <li v-for="member in recipientCandidates" :key="member.memberId">
          <button
            type="button"
            class="recipient-list__item"
            :class="{ 'recipient-list__item--picked': pickedRecipientId === member.memberId }"
            :aria-pressed="pickedRecipientId === member.memberId"
            @click="pickedRecipientId = member.memberId"
          >
            <span>{{ memberLabel(member) }} · {{ member.email }}</span>
            <span v-if="pickedRecipientId === member.memberId" class="x-fc--secondary">
              선택됨
            </span>
          </button>
        </li>
      </ul>
    </x-box>
    <template #action>
      <x-button text="취소" @click="setRecipientDialog(false)" />
      <x-button
        shape="solid"
        color="primary"
        text="이 회원에게 보내기로"
        :disabled="pickedRecipientId === null"
        @click="confirmRecipient"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.notification-table--stale {
  opacity: var(--x-opacity-disabled);
  transition: opacity 0.15s;
}
.notification-item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-2xs);
  width: 100%;
  padding: 0;
  border: 0;
  background: none;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.notification-item:hover {
  text-decoration: underline;
}
.notification-item--unread {
  font-weight: 700;
}
.notification-item__content {
  font-weight: 400;
}
.recipient-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.recipient-bar__chip {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-height: var(--x-size-base-sm-md);
  padding: 0 var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  font-weight: 600;
}
.recipient-bar__send {
  margin-left: auto;
}
.recipient-search {
  display: flex;
  gap: var(--x-spacing-sm);
}
.recipient-list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  max-height: 256px;
  overflow-y: auto;
}
.recipient-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  width: 100%;
  min-height: var(--x-size-base-lg);
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border: var(--x-border-width-control) solid var(--x-color-border-base);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
  font: inherit;
  color: inherit;
  text-align: left;
  cursor: pointer;
}
.recipient-list__item:hover {
  background: var(--x-color-bg-hover);
}
.recipient-list__item--picked {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-selected);
}
</style>
