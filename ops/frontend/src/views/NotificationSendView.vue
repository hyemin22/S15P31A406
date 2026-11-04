<script setup lang="ts">
import { computed, ref } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import { searchMembers, type MemberSearchItem } from '@/api/member'
import {
  SEND_CONTENT_MAX_LENGTH,
  SEND_MAX_MEMBERS,
  SEND_TITLE_MAX_LENGTH,
  SEND_URL_MAX_LENGTH,
  sendNotification,
  type NotificationChannel,
  type NotificationTarget,
  type SendChannelResult,
  type SendNotificationResult,
  type SendStatus,
} from '@/api/notification'
import { memberLabel } from '@/lib/member'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

// 관리자 알림 보내기(NOTI-05). 고른 회원이나 전체 회원에게 직접 쓴 제목 · 내용을 보냅니다.
// 보낸 기록은 남기지 않고(서버 로그만), 결과는 보낸 직후 화면 위쪽에 채널별로 알려 줍니다.

const CHANNELS: NotificationChannel[] = ['PLATFORM', 'TEAMS', 'OUTLOOK']
const CHANNEL_LABEL: Record<NotificationChannel, string> = {
  PLATFORM: '플랫폼 알림',
  TEAMS: 'Teams',
  OUTLOOK: 'Outlook',
}
const STATUS: Record<SendStatus, { label: string; tone: StatusTone }> = {
  SENT: { label: '보냄', tone: 'success' },
  QUEUED: { label: '보내는 중', tone: 'info' },
  FAILED: { label: '실패', tone: 'danger' },
  DISABLED: { label: '설정 안 됨', tone: 'disabled' },
}

const targetItems = [
  { value: 'ALL', text: '전체 회원' },
  { value: 'MEMBERS', text: '회원 선택' },
]
const channelItems = [
  { value: 'PLATFORM', text: '플랫폼 알림(알림함)' },
  { value: 'TEAMS', text: 'Teams 운영 채널' },
  { value: 'OUTLOOK', text: 'Outlook 메일' },
]

const target = ref<NotificationTarget>('MEMBERS')
const members = ref<MemberSearchItem[]>([])
const channels = ref<NotificationChannel[]>(['PLATFORM'])
const title = ref('')
const content = ref('')
const url = ref('')

type FormField = 'channels' | 'title' | 'content' | 'url'
const formRef = ref<{ validate: () => boolean } | null>(null)
const fieldErrors = ref<Partial<Record<FormField, string>>>({})
const membersError = ref<string | null>(null)
const formError = ref<string | null>(null)

const confirmOpen = ref(false)
const sending = ref(false)
const sendError = ref<string | null>(null)
const result = ref<SendNotificationResult | null>(null)

function invalidRule(field: FormField) {
  return () => fieldErrors.value[field] ?? true
}

function selectTarget(value: unknown) {
  if (value === 'ALL' || value === 'MEMBERS') target.value = value
  membersError.value = null
}

/** 서버(SendNotificationRequest)와 같이 https:// 주소나 /로 시작하는 포털 화면 경로만 받습니다. */
function urlProblem(value: string): string | null {
  if (!value) return null
  if (value.startsWith('https://') || (value.startsWith('/') && !value.startsWith('//'))) {
    return null
  }
  return 'https:// 주소나 /로 시작하는 포털 화면 경로를 입력하세요.'
}

function validate(): boolean {
  const errors: Partial<Record<FormField, string>> = {}
  if (channels.value.length === 0) errors.channels = '채널을 하나 이상 고르세요.'
  if (title.value.trim() === '') errors.title = '필수 입력 항목입니다.'
  if (content.value.trim() === '') errors.content = '필수 입력 항목입니다.'
  const problem = urlProblem(url.value.trim())
  if (problem) errors.url = problem
  fieldErrors.value = errors
  formRef.value?.validate()
  membersError.value =
    target.value === 'MEMBERS' && members.value.length === 0
      ? '받는 회원을 한 명 이상 고르세요.'
      : null
  const valid = Object.keys(errors).length === 0 && membersError.value === null
  formError.value = valid ? null : '표시한 항목을 고쳐 주세요.'
  return valid
}

function openConfirm() {
  sendError.value = null
  if (validate()) confirmOpen.value = true
}

const recipientSummary = computed(() =>
  target.value === 'ALL' ? '전체 회원' : `회원 ${members.value.length}명`,
)
const channelSummary = computed(() =>
  CHANNELS.filter((channel) => channels.value.includes(channel))
    .map((channel) => CHANNEL_LABEL[channel])
    .join(' · '),
)

/** 서버가 알려 준 칸별 오류(400 error.fields)를 입력칸에 보여 줍니다. 보여 줄 칸이 없으면 false입니다. */
function showServerFieldErrors(error: unknown): boolean {
  if (!(error instanceof ApiError) || error.status !== 400 || error.fields.length === 0) {
    return false
  }
  const errors: Partial<Record<FormField, string>> = {}
  const memberReasons: string[] = []
  for (const { field, reason } of error.fields) {
    if (field === 'memberIds') memberReasons.push(reason)
    const formField = (['channels', 'title', 'content', 'url'] as const).find((f) => f === field)
    if (formField && !errors[formField]) errors[formField] = reason
  }
  fieldErrors.value = errors
  formRef.value?.validate()
  membersError.value = memberReasons.length > 0 ? memberReasons.join(' ') : null
  formError.value = '표시한 항목을 고쳐 주세요.'
  return true
}

function resetForm() {
  target.value = 'MEMBERS'
  members.value = []
  channels.value = ['PLATFORM']
  title.value = ''
  content.value = ''
  url.value = ''
  fieldErrors.value = {}
  membersError.value = null
  formError.value = null
}

async function send() {
  if (sending.value) return
  sending.value = true
  sendError.value = null
  try {
    result.value = await sendNotification({
      target: target.value,
      memberIds: target.value === 'MEMBERS' ? members.value.map((m) => m.memberId) : [],
      // 서버와 같은 순서로 보냅니다.
      channels: CHANNELS.filter((channel) => channels.value.includes(channel)),
      title: title.value.trim(),
      content: content.value.trim(),
      url: url.value.trim() || null,
    })
    confirmOpen.value = false
    // 같은 알림을 두 번 보내지 않게 입력을 비웁니다.
    resetForm()
  } catch (error) {
    if (showServerFieldErrors(error)) {
      confirmOpen.value = false
      return
    }
    sendError.value =
      error instanceof ApiError && error.status === 403
        ? '관리자만 알림을 보낼 수 있습니다.'
        : errorMessage(error)
  } finally {
    sending.value = false
  }
}

function onConfirmOpen(open: boolean) {
  if (!open && !sending.value) confirmOpen.value = false
}

/** 채널 결과 한 줄의 설명입니다. */
function resultText(each: SendChannelResult): string {
  if (each.status === 'DISABLED') return '연동 설정(webhook URL)이 없어 보내지 않았습니다.'
  const parts: string[] = []
  if (each.channel === 'PLATFORM') parts.push(`${each.sentCount}명의 알림함에 남겼습니다.`)
  else if (each.channel === 'TEAMS' && each.sentCount > 0) parts.push('운영 채널에 게시합니다.')
  else if (each.sentCount > 0) parts.push(`${each.sentCount}명에게 메일을 보냅니다.`)
  if (each.failedCount > 0) parts.push(`${each.failedCount}명 실패`)
  if (each.detail) parts.push(`(${each.detail})`)
  return parts.join(' ')
}

const resultHasProblem = computed(
  () =>
    result.value?.channels.some(
      (each) => each.status === 'FAILED' || each.status === 'DISABLED' || each.failedCount > 0,
    ) ?? false,
)

// 받는 회원 고르기. 담당 현업자 변경과 같은 회원 검색(OPS-13)으로 찾아 여러 명을 한 번에 더합니다. 퇴사자는 나오지 않습니다.
const pickerOpen = ref(false)
const keyword = ref('')
const candidates = ref<MemberSearchItem[] | null>(null)
const searching = ref(false)
const searchError = ref<string | null>(null)
const picked = ref<MemberSearchItem[]>([])

const chosenIds = computed(() => new Set(members.value.map((m) => m.memberId)))
const pickLimitReached = computed(
  () => members.value.length + picked.value.length >= SEND_MAX_MEMBERS,
)

function setPicker(open: boolean) {
  pickerOpen.value = open
  if (open) {
    keyword.value = ''
    candidates.value = null
    searchError.value = null
    picked.value = []
  }
}

async function search() {
  const value = keyword.value.trim()
  if (!value) {
    searchError.value = '이름·사번·부서·이메일을 입력하세요.'
    return
  }
  searching.value = true
  searchError.value = null
  try {
    candidates.value = await searchMembers(value)
  } catch (error) {
    candidates.value = null
    searchError.value = errorMessage(error)
  } finally {
    searching.value = false
  }
}

function isPicked(member: MemberSearchItem): boolean {
  return picked.value.some((m) => m.memberId === member.memberId)
}

function togglePick(member: MemberSearchItem) {
  if (isPicked(member)) picked.value = picked.value.filter((m) => m.memberId !== member.memberId)
  else if (!pickLimitReached.value) picked.value = [...picked.value, member]
}

function addPicked() {
  members.value = [...members.value, ...picked.value]
  membersError.value = null
  pickerOpen.value = false
}

function removeMember(memberId: number) {
  members.value = members.value.filter((m) => m.memberId !== memberId)
}
</script>

<template>
  <PageHeader title="알림 보내기">
    <template #description>
      <p>회원에게 직접 쓴 알림을 플랫폼 알림 · Teams · Outlook으로 보냅니다.</p>
    </template>
  </PageHeader>

  <div
    v-if="result"
    class="send-notice"
    :class="resultHasProblem ? 'send-notice--warning' : 'send-notice--success'"
    role="status"
    data-testid="send-result"
  >
    <x-icon
      :icon="resultHasProblem ? 'alert-triangle' : 'check-circle'"
      size="sm"
      class="send-notice__icon"
    />
    <div class="hp-grow">
      <p class="hp-fw--bold">받는 사람 {{ result.recipientCount }}명에게 알림을 보냈습니다.</p>
      <ul class="send-result">
        <li v-for="each in result.channels" :key="each.channel" class="send-result__item">
          <span class="send-result__channel">{{ CHANNEL_LABEL[each.channel] }}</span>
          <StatusBadge :tone="STATUS[each.status].tone">{{
            STATUS[each.status].label
          }}</StatusBadge>
          <span>{{ resultText(each) }}</span>
        </li>
      </ul>
      <p class="send-notice__note">
        Teams · Outlook은 서버가 차례로 보내고, 실패하면 1분 간격으로 3번 다시 보냅니다.
      </p>
    </div>
    <x-icon-button
      icon="x-close"
      shape="borderless"
      size="xsmall"
      label="결과 알림 닫기"
      @click="result = null"
    />
  </div>

  <SectionCard title="알림 내용">
    <x-form id="notification-send-form" ref="formRef" @submit="openConfirm">
      <x-form-item label="받는 사람" required>
        <x-box contents-gap="small" class="send-form__stack">
          <x-radio-field
            :model-value="target"
            :items="targetItems"
            aria-label="받는 사람"
            @update:model-value="selectTarget"
          />
          <p v-if="target === 'ALL'" class="x-fc--secondary hp-fs--sm">
            퇴사자를 뺀 모든 회원에게 보냅니다.
          </p>
          <template v-else>
            <x-box auto-layout="row" wrap contents-gap="xsmall" align="center">
              <x-chip
                v-for="member in members"
                :key="member.memberId"
                :text="memberLabel(member)"
                remove-button
                @delete="removeMember(member.memberId)"
              />
              <span v-if="members.length === 0" class="x-fc--tertiary">
                고른 회원이 없습니다.
              </span>
              <x-button
                size="small"
                icon="plus"
                text="회원 추가"
                :disabled="members.length >= SEND_MAX_MEMBERS"
                @click="setPicker(true)"
              />
            </x-box>
            <p class="x-fc--secondary hp-fs--sm">
              {{ members.length }}명 · 한 번에 최대 {{ SEND_MAX_MEMBERS }}명까지 고릅니다.
            </p>
          </template>
          <p v-if="membersError" class="x-fc--error hp-fs--sm" role="alert">
            {{ membersError }}
          </p>
        </x-box>
      </x-form-item>

      <x-form-item label="채널" required>
        <x-checkbox-field
          v-model="channels"
          :items="channelItems"
          essential
          :rules="invalidRule('channels')"
        />
      </x-form-item>

      <x-form-item label="제목" required>
        <x-text-field
          v-model="title"
          name="title"
          essential
          :maxlength="SEND_TITLE_MAX_LENGTH"
          placeholder="예: 플랫폼 점검 안내"
          :rules="invalidRule('title')"
        />
      </x-form-item>

      <x-form-item label="내용" required>
        <x-text-area
          v-model="content"
          name="content"
          essential
          :rows="6"
          counter
          :maxlength="SEND_CONTENT_MAX_LENGTH"
          :rules="invalidRule('content')"
        />
      </x-form-item>

      <x-form-item>
        <template #label>연결 주소 <span class="send-form__optional">선택</span></template>
        <x-text-field
          v-model="url"
          name="url"
          :maxlength="SEND_URL_MAX_LENGTH"
          placeholder="예: /apps/12 또는 https://…"
          helper-text="알림을 눌렀을 때 열 배포 포털 화면 경로(/로 시작)나 https:// 주소입니다."
          :rules="invalidRule('url')"
        />
      </x-form-item>
    </x-form>

    <p v-if="formError" role="alert" class="x-fc--error">{{ formError }}</p>
    <x-box auto-layout="row" justify="end">
      <x-button
        type="submit"
        form="notification-send-form"
        shape="solid"
        color="primary"
        icon="send-01"
        text="보내기"
      />
    </x-box>
  </SectionCard>

  <x-modal
    :open="confirmOpen"
    alert
    :closable="false"
    title="알림을 보낼까요?"
    size="medium"
    @update:open="onConfirmOpen"
  >
    <x-box contents-gap="medium">
      <dl class="send-confirm">
        <dt>받는 사람</dt>
        <dd data-testid="confirm-recipients">{{ recipientSummary }}</dd>
        <dt>채널</dt>
        <dd data-testid="confirm-channels">{{ channelSummary }}</dd>
        <dt>제목</dt>
        <dd data-testid="confirm-title">{{ title.trim() }}</dd>
      </dl>
      <p class="x-fc--secondary">보낸 알림은 되돌릴 수 없습니다.</p>
      <p v-if="sendError" role="alert" class="x-fc--error">{{ sendError }}</p>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="sending" @click="confirmOpen = false" />
      <x-button
        shape="solid"
        color="primary"
        :text="sending ? '보내는 중…' : '보내기'"
        :disabled="sending"
        @click="send"
      />
    </template>
  </x-modal>

  <x-modal :open="pickerOpen" title="받는 회원 고르기" size="small" @update:open="setPicker">
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        찾은 회원을 눌러 고르고 「추가」를 누릅니다. 퇴사자는 나오지 않습니다.
      </p>
      <form class="member-search" @submit.prevent="search">
        <x-text-field
          id="member-keyword"
          v-model="keyword"
          class="hp-grow"
          aria-label="회원 검색어"
          placeholder="이름·사번·부서·이메일"
        />
        <x-button type="submit" :text="searching ? '찾는 중…' : '검색'" :disabled="searching" />
      </form>
      <p v-if="searchError" class="x-fc--error" role="alert">{{ searchError }}</p>
      <p v-else-if="candidates && candidates.length === 0" class="x-fc--secondary">
        찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
      </p>
      <ul v-else-if="candidates" class="member-list" aria-label="회원 후보">
        <li v-for="member in candidates" :key="member.memberId">
          <button
            type="button"
            class="member-list__item"
            :class="{ 'member-list__item--picked': isPicked(member) }"
            :aria-pressed="isPicked(member)"
            :disabled="chosenIds.has(member.memberId) || (!isPicked(member) && pickLimitReached)"
            @click="togglePick(member)"
          >
            <span>{{ memberLabel(member) }} · {{ member.email }}</span>
            <span v-if="chosenIds.has(member.memberId)" class="x-fc--secondary">추가됨</span>
            <span v-else-if="isPicked(member)" class="x-fc--secondary">선택됨</span>
          </button>
        </li>
      </ul>
    </x-box>
    <template #action>
      <x-button text="취소" @click="setPicker(false)" />
      <x-button
        shape="solid"
        color="primary"
        :text="picked.length > 0 ? `${picked.length}명 추가` : '추가'"
        :disabled="picked.length === 0"
        @click="addPicked"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.send-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
}
.send-notice__icon {
  margin-top: var(--x-spacing-2xs);
}
.send-notice--success {
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-badge-success-fg);
}
.send-notice--warning {
  background: var(--x-color-badge-warning-bg);
  color: var(--x-color-badge-warning-fg);
}
.send-notice__note {
  margin-top: var(--x-spacing-xs);
  font-size: 13px;
}
.send-result {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  margin-top: var(--x-spacing-sm);
}
.send-result__item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.send-result__channel {
  min-width: 88px;
  font-weight: 600;
}
.send-form__stack {
  width: 100%;
  min-width: 0;
}
.send-form__optional {
  margin-left: var(--x-spacing-xs);
  color: var(--x-color-fg-tertiary);
  font-weight: 400;
}
.send-confirm {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: var(--x-spacing-sm) var(--x-spacing-lg);
}
.send-confirm dt {
  color: var(--x-color-fg-secondary);
}
.send-confirm dd {
  font-weight: 600;
  overflow-wrap: anywhere;
}
.member-search {
  display: flex;
  gap: var(--x-spacing-sm);
}
.member-list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  max-height: 256px;
  overflow-y: auto;
}
.member-list__item {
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
.member-list__item:hover:not(:disabled) {
  background: var(--x-color-bg-hover);
}
.member-list__item:disabled {
  opacity: var(--x-opacity-disabled);
  cursor: not-allowed;
}
.member-list__item--picked {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-selected);
}
</style>
