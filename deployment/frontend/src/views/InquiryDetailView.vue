<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { getSession } from '@/auth/runtime'
import {
  ATTACHMENT_ACCEPT,
  ATTACHMENT_EXTENSIONS,
  ATTACHMENT_MAX_BYTES,
  closeInquiry,
  getInquiry,
  INQUIRY_STATUS,
  INQUIRY_TYPES,
  inquiryCategoryLabel,
  inquiryMemberLabel,
  inquiryTypeLabel,
  processInquiry,
  replyInquiry,
  saveInquiryAttachment,
  type InquiryDetail,
  type InquiryStatus,
  type InquiryType,
} from '@/api/inquiry'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import {
  attachmentItem,
  notifyAttachmentFailures,
  notifyRejected,
  pastedFiles,
  syncAttachments,
} from '@/lib/inquiryAttachments'
import { notify, type XFileItem } from '@/components/x'
import NoticeBox from '@/components/common/NoticeBox.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'

// INQ-03 문의 상세(S15P31A406-434). 로그인한 사용자는 모두 읽고, 답은 작성자와 관리자, 닫기는 작성자,
// 상태 · 문의 유형 변경은 관리자만 합니다. 실제 권한은 API가 다시 확인합니다.
// 글 · 답의 첨부는 누구나 내려받고, 답을 쓸 때 첨부를 함께 올립니다(S15P31A406-491).
const props = defineProps<{ inquiryId: number }>()

const REPLY_MAX = 4000
/** 관리자가 고를 수 있는 다음 상태. 접수로 되돌릴 수는 없습니다. */
const NEXT_STATUSES: InquiryStatus[] = ['IN_PROGRESS', 'NEED_INFO', 'ANSWERED', 'CLOSED']
/** 이 상태로 바꿀 때는 답이 있어야 합니다. */
const REPLY_REQUIRED: InquiryStatus[] = ['NEED_INFO', 'ANSWERED']

const { info } = getSession()
const isAdmin = info.value?.roles.includes('ADMIN') === true

const inquiry = ref<InquiryDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')
const reply = ref('')
const nextStatus = ref<InquiryStatus | undefined>(undefined)
const nextType = ref<InquiryType | undefined>(undefined)
const saving = ref(false)
const saveError = ref('')
const closeOpen = ref(false)
/** 답과 함께 올릴 첨부. 답을 저장한 뒤 그 답에 올립니다. */
const replyFiles = ref<XFileItem[]>([])
const replyUploader = ref<{ add: (files: File[]) => void } | null>(null)

const isAuthor = computed(
  () => inquiry.value !== null && info.value?.memberId === String(inquiry.value.author.memberId),
)
const closed = computed(() => inquiry.value?.status === 'CLOSED')
const canReply = computed(() => !closed.value && (isAuthor.value || isAdmin))
const hasReply = computed(() => inquiry.value?.replies.some((item) => !item.system) === true)

const statusItems = computed(() =>
  NEXT_STATUSES.filter((status) => status !== inquiry.value?.status).map((status) => ({
    value: status,
    text: INQUIRY_STATUS[status].label,
  })),
)
const typeItems = computed(() =>
  INQUIRY_TYPES.filter((item) => item.value !== inquiry.value?.inquiryType).map((item) => ({
    value: item.value,
    text: `${inquiryCategoryLabel(item.category)} · ${item.text}`,
  })),
)

const rows = computed(() => {
  const value = inquiry.value
  if (!value) return []
  return [
    { label: '문의 번호', text: `#${value.inquiryId}` },
    {
      label: '분류',
      text: `${inquiryCategoryLabel(value.category)} · ${inquiryTypeLabel(value.inquiryType)}`,
    },
    { label: '작성자', text: inquiryMemberLabel(value.author) },
    { label: '접수 시각', text: formatDateTime(value.createdAt) },
    { label: '접수 경로', text: value.source === 'MCP' ? 'AI 도구' : '포털' },
  ]
})

async function load() {
  notFound.value = false
  loadError.value = ''
  try {
    inquiry.value = await getInquiry(props.inquiryId)
  } catch (e) {
    inquiry.value = null
    if (e instanceof ApiError && e.status === 404) notFound.value = true
    else loadError.value = '문의를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.'
  }
}

watch(() => props.inquiryId, load, { immediate: true })

/** 작성자는 답만, 관리자는 답 · 상태 · 문의 유형을 한 번에 남깁니다(INQ-04 · 06). */
async function save() {
  const text = reply.value.trim()
  saveError.value = ''
  if (nextStatus.value && REPLY_REQUIRED.includes(nextStatus.value) && !text) {
    saveError.value = `${INQUIRY_STATUS[nextStatus.value].label}(으)로 바꾸려면 답을 함께 써 주세요.`
    return
  }
  if (!text && replyFiles.value.length) {
    saveError.value = '첨부를 올리려면 답을 함께 써 주세요.'
    return
  }
  if (!text && !nextStatus.value && !nextType.value) {
    saveError.value = '답을 써 주세요.'
    return
  }
  saving.value = true
  try {
    const saved = isAdmin
      ? await processInquiry(props.inquiryId, {
          status: nextStatus.value,
          inquiryType: nextType.value,
          reply: text || undefined,
        })
      : await replyInquiry(props.inquiryId, text)
    inquiry.value = saved
    if (replyFiles.value.length) {
      // 방금 단 답은 내가 쓴 마지막 답입니다(변경 기록 제외).
      const myReply = [...saved.replies]
        .reverse()
        .find((item) => !item.system && String(item.author.memberId) === info.value?.memberId)
      const failed = myReply
        ? await syncAttachments(props.inquiryId, replyFiles.value, [], myReply.replyId)
        : replyFiles.value.map((item) => item.name)
      notifyAttachmentFailures(failed)
      inquiry.value = await getInquiry(props.inquiryId)
    }
    reply.value = ''
    replyFiles.value = []
    nextStatus.value = undefined
    nextType.value = undefined
    notify({ text: '저장했습니다.', color: 'success' })
  } catch (e) {
    saveError.value =
      e instanceof ApiError ? e.message : '저장하지 못했습니다. 잠시 후 다시 시도해 주세요.'
  } finally {
    saving.value = false
  }
}

/** 첨부 이름을 누르면 내려받습니다. 인증 헤더가 필요해 파일 본문을 받아 저장합니다. */
async function download(file: XFileItem) {
  if (file.id == null) return
  try {
    await saveInquiryAttachment(props.inquiryId, { attachmentId: file.id, fileName: file.name })
  } catch (e) {
    notify({
      text:
        e instanceof ApiError
          ? e.message
          : '첨부를 내려받지 못했습니다. 잠시 후 다시 시도해 주세요.',
      color: 'error',
    })
  }
}

/** 답 칸에 스크린샷 · 파일을 붙여 넣으면 첨부로 더합니다. */
function onReplyPaste(event: ClipboardEvent) {
  const files = pastedFiles(event)
  if (!files.length) return
  event.preventDefault()
  replyUploader.value?.add(files)
}

async function confirmClose() {
  saving.value = true
  saveError.value = ''
  try {
    inquiry.value = await closeInquiry(props.inquiryId)
    notify({ text: '문의를 닫았습니다.', color: 'success' })
  } catch (e) {
    saveError.value =
      e instanceof ApiError ? e.message : '문의를 닫지 못했습니다. 잠시 후 다시 시도해 주세요.'
  } finally {
    saving.value = false
    closeOpen.value = false
  }
}
</script>

<template>
  <PageHeader
    :title="inquiry ? inquiry.title : '문의'"
    :breadcrumbs="[{ label: '문의', to: { name: 'inquiry-list' } }]"
  >
    <template v-if="inquiry && isAuthor && !closed" #actions>
      <x-button
        icon="edit-05"
        text="글 고치기"
        :to="{ name: 'inquiry-edit', params: { inquiryId: inquiry.inquiryId } }"
      />
      <x-button text="문의 닫기" :disabled="saving" @click="closeOpen = true" />
    </template>
  </PageHeader>

  <SectionCard v-if="notFound">
    <p>문의를 찾을 수 없습니다. 지워졌거나 볼 수 없는 문의입니다.</p>
    <x-box auto-layout="row">
      <x-button text="문의 목록으로" :to="{ name: 'inquiry-list' }" />
    </x-box>
  </SectionCard>
  <p v-else-if="loadError" role="alert" class="inquiry-detail__error">{{ loadError }}</p>
  <span v-else-if="!inquiry" role="status" class="sr-only">문의를 불러오는 중</span>

  <template v-if="inquiry">
    <SectionCard title="문의 정보">
      <template #actions>
        <x-badge
          v-if="inquiry.editedAt"
          size="small"
          color="neutral"
          text="수정됨"
          :title="`${formatDateTime(inquiry.editedAt)}에 고침`"
        />
        <x-status-badge
          :color="INQUIRY_STATUS[inquiry.status].color"
          :text="INQUIRY_STATUS[inquiry.status].label"
        />
      </template>
      <!-- 넓은 화면에서는 조회 영역처럼 한 줄에 세 항목씩, 내용은 한 줄 전체로 둡니다. -->
      <x-form readonly label-width="short" class="inquiry-detail__info">
        <x-form-item v-for="row in rows" :key="row.label" :label="row.label">
          <span>{{ row.text }}</span>
        </x-form-item>
        <x-form-item label="관련 앱">
          <x-button
            v-if="inquiry.project"
            shape="hyperlink"
            class="inquiry-detail__project"
            :text="inquiry.project.name"
            :to="{ name: 'app-detail', params: { projectId: inquiry.project.projectId } }"
          />
          <span v-else class="x-fc--secondary">—</span>
        </x-form-item>
        <x-form-item label="오류 코드">
          <span :class="{ 'x-fc--secondary': !inquiry.errorCode }">
            {{ inquiry.errorCode ?? '—' }}
          </span>
        </x-form-item>
        <x-form-item label="오류 메시지" class="inquiry-detail__span-2">
          <span class="hp-break" :class="{ 'x-fc--secondary': !inquiry.errorMessage }">
            {{ inquiry.errorMessage ?? '—' }}
          </span>
        </x-form-item>
        <x-form-item label="내용" class="inquiry-detail__span-all">
          <p class="hp-pre inquiry-detail__content">{{ inquiry.content }}</p>
        </x-form-item>
        <x-form-item
          v-if="inquiry.attachments.length"
          label="첨부파일"
          class="inquiry-detail__span-all"
        >
          <x-file-downloader
            class="inquiry-detail__files"
            :files="inquiry.attachments.map(attachmentItem)"
            @download="download"
          />
        </x-form-item>
      </x-form>
    </SectionCard>

    <SectionCard :title="`답변 (${inquiry.replyCount}건)`">
      <!-- 사람이 쓴 답은 문의 정보와 같은 항목형 표로 하나씩, 관리자의 변경 기록(system)은 그 사이에 한 줄로 시간순으로 둡니다. -->
      <div v-if="inquiry.replies.length" class="inquiry-detail__replies">
        <template v-for="item in inquiry.replies" :key="item.replyId">
          <p v-if="item.system" class="x-fc--secondary hp-fs--sm inquiry-detail__system">
            <x-icon icon="info-circle" size="xs" />
            <span>{{ item.author.name }} · {{ item.content }}</span>
            <span class="hp-num">{{ formatDateTime(item.createdAt) }}</span>
          </p>
          <x-form v-else readonly label-width="short" class="inquiry-detail__info">
            <x-form-item label="작성자" class="inquiry-detail__span-2">
              <span>{{ inquiryMemberLabel(item.author) }}</span>
              <x-badge v-if="item.author.admin" size="small" color="primary" text="관리자" />
            </x-form-item>
            <x-form-item label="작성 시각">
              <span>{{ formatDateTime(item.createdAt) }}</span>
            </x-form-item>
            <x-form-item label="내용" class="inquiry-detail__span-all">
              <p class="hp-pre inquiry-detail__content">{{ item.content }}</p>
            </x-form-item>
            <x-form-item
              v-if="item.attachments.length"
              label="첨부파일"
              class="inquiry-detail__span-all"
            >
              <x-file-downloader
                class="inquiry-detail__files"
                :files="item.attachments.map(attachmentItem)"
                @download="download"
              />
            </x-form-item>
          </x-form>
        </template>
      </div>
      <p v-if="!hasReply" class="x-fc--secondary">아직 답이 없습니다.</p>

      <template v-if="canReply">
        <x-form label-width="short">
          <template v-if="isAdmin">
            <x-form-item
              label="상태"
              info="추가 정보 요청 · 답변 완료로 바꿀 때는 답을 함께 씁니다."
            >
              <x-dropdown
                v-model="nextStatus"
                :items="statusItems"
                no-select
                msg-no-select="상태 그대로"
                placeholder="상태 그대로"
                aria-label="상태 바꾸기"
              />
            </x-form-item>
            <x-form-item label="문의 유형">
              <x-dropdown
                v-model="nextType"
                :items="typeItems"
                no-select
                msg-no-select="문의 유형 그대로"
                placeholder="문의 유형 그대로"
                aria-label="문의 유형 바꾸기"
              />
            </x-form-item>
          </template>
          <x-form-item label="답">
            <x-text-area
              v-model="reply"
              :rows="4"
              :maxlength="REPLY_MAX"
              counter
              aria-label="답"
              :placeholder="
                isAdmin
                  ? '처리 내용이나 추가로 필요한 정보를 써 주세요.'
                  : '관리자에게 덧붙일 내용을 써 주세요. 비밀값 · 회사 데이터 · 로그 원문은 넣지 마세요.'
              "
              @paste="onReplyPaste"
            />
          </x-form-item>
          <x-form-item
            label="첨부파일"
            info="이미지(PNG · JPG · GIF · WebP), PDF, TXT를 합계 100MB까지 답에 붙입니다. 스크린샷은 답 칸에 붙여 넣어도 됩니다."
          >
            <x-file-uploader
              ref="replyUploader"
              v-model="replyFiles"
              :max-total-bytes="ATTACHMENT_MAX_BYTES"
              :extensions="ATTACHMENT_EXTENSIONS"
              :accept="ATTACHMENT_ACCEPT"
              :disabled="saving"
              @reject="notifyRejected"
            />
          </x-form-item>
        </x-form>
        <p v-if="saveError" role="alert" class="inquiry-detail__error">{{ saveError }}</p>
        <x-action-bar>
          <x-button
            shape="solid"
            color="primary"
            :text="isAdmin ? '저장' : '답 달기'"
            :disabled="saving"
            @click="save"
          />
        </x-action-bar>
      </template>
      <p v-else-if="!closed" class="x-fc--secondary">작성자와 관리자만 답할 수 있습니다.</p>
    </SectionCard>

    <!-- 종료 안내는 답변 카드와 구분되도록 카드 밑에 따로 둡니다. -->
    <NoticeBox v-if="closed">
      <x-box auto-layout="row" align="center" contents-gap="small" wrap>
        <span>종료된 문의입니다. 더 문의할 내용이 있으면 새 문의를 써 주세요.</span>
        <x-button size="small" text="새 문의 쓰기" :to="{ name: 'inquiry-new' }" />
      </x-box>
    </NoticeBox>
  </template>

  <x-modal v-model:open="closeOpen" title="문의 닫기" alert block-outside>
    <p>닫으면 다시 열 수 없고 답도 더 달 수 없습니다. 문의를 닫을까요?</p>
    <template #action>
      <x-button text="취소" @click="closeOpen = false" />
      <x-button
        shape="solid"
        color="primary"
        text="닫기"
        :disabled="saving"
        @click="confirmClose"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.inquiry-detail__error {
  color: var(--x-color-fg-error);
}
/* 띄어쓰기 없는 긴 주소 · 오류 문구도 칸 안에서 줄을 바꿔 페이지 전체에 가로 스크롤이 생기지 않게 합니다. */
.inquiry-detail__content {
  margin: 0;
  padding: var(--x-spacing-sm) 0;
  line-height: 22px;
  overflow-wrap: anywhere;
}
/* x-button은 한 줄로 그리므로 긴 앱 이름 링크는 칸 폭에 맞춰 줄을 바꿉니다. */
.inquiry-detail__project {
  flex: 0 1 auto;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
  text-align: left;
}
.inquiry-detail__span-all {
  grid-column: 1 / -1;
}
@media (min-width: 1024px) {
  .inquiry-detail__info {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .inquiry-detail__span-2 {
    grid-column: span 2;
  }
}
.inquiry-detail__replies {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xl);
}
.inquiry-detail__system {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
  margin: 0;
}
</style>
