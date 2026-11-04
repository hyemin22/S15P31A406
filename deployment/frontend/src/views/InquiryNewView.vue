<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getSession } from '@/auth/runtime'
import {
  ATTACHMENT_ACCEPT,
  ATTACHMENT_EXTENSIONS,
  ATTACHMENT_MAX_BYTES,
  createInquiry,
  getInquiry,
  INQUIRY_CATEGORIES,
  INQUIRY_TYPES,
  RESTRICTED_INQUIRY_TYPE,
  updateInquiry,
  type InquiryAttachment,
  type InquiryType,
} from '@/api/inquiry'
import { ApiError } from '@/api/http'
import { getDashboard, getProject } from '@/api/project'
import { notify, type XFileItem, type XRule } from '@/components/x'
import {
  attachmentItem,
  notifyAttachmentFailures,
  notifyRejected,
  pastedFiles,
  syncAttachments,
} from '@/lib/inquiryAttachments'
import NoticeBox from '@/components/common/NoticeBox.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'

// INQ-02 문의 쓰기(S15P31A406-434). ?projectId=로 오면(확인용 배포 · 앱 상세의 「관리자에게 문의」) 관련 앱이 골라져 있습니다.
// inquiryId가 있으면 작성자의 글 고치기(INQ-07, S15P31A406-490)입니다. 지금 글로 채우고 보낸 값으로 모두 바꿉니다.
// 첨부(S15P31A406-491)는 글을 저장한 뒤 하나씩 올리고, 고치기에서 뺀 첨부는 그때 뺍니다.
const props = defineProps<{ inquiryId?: number }>()

const TITLE_MAX = 100
const CONTENT_MAX = 4000
const ERROR_CODE_MAX = 50
const ERROR_MESSAGE_MAX = 300

/** 내용의 다섯 단계 머리말. 이 순서대로 쓰도록 미리 채워 둡니다. */
const CONTENT_TEMPLATE = [
  '하려던 작업:',
  '발생한 문제:',
  '시도한 조치 · 결과:',
  '관리자 도움이 필요한 이유:',
  '요청 사항:',
].join('\n\n')

const route = useRoute()
const router = useRouter()

const form = ref<{ validate: () => boolean } | null>(null)
const title = ref('')
const category = ref<string | null>(null)
const inquiryType = ref<string | null>(null)
const content = ref(props.inquiryId == null ? CONTENT_TEMPLATE : '')
/** 「선택 안 함」을 고르면 x-dropdown이 undefined를 넣습니다. */
const projectId = ref<number | null | undefined>(null)
const errorCode = ref('')
const errorMessage = ref('')
const projects = ref<{ value: number; text: string }[]>([])
/** 첨부 목록(S15P31A406-491). 글을 저장한 뒤 새 파일을 올리고 뺀 첨부를 뺍니다. */
const attachments = ref<XFileItem[]>([])
/** 고치기 전에 올라가 있던 첨부 */
const savedAttachments = ref<InquiryAttachment[]>([])
const uploader = ref<{ add: (files: File[]) => void } | null>(null)
/** 고치기는 지금 글을 받은 뒤에 폼을 보여 줍니다. */
const ready = ref(props.inquiryId == null)
const submitting = ref(false)
const submitError = ref('')

const typeItems = computed(() =>
  INQUIRY_TYPES.filter((item) => item.category === category.value).map(({ value, text }) => ({
    value,
    text,
  })),
)
const restricted = computed(() => inquiryType.value === RESTRICTED_INQUIRY_TYPE)

watch(category, () => {
  if (!typeItems.value.some((item) => item.value === inquiryType.value)) inquiryType.value = null
})

const REQUIRED: XRule = (value) =>
  value == null || String(value).trim() === '' ? '필수 입력 항목입니다.' : true
const CONTENT_RULE: XRule = (value) =>
  String(value ?? '').trim() === CONTENT_TEMPLATE.trim() ? '내용을 써 주세요.' : REQUIRED(value)

/** 내 앱(앱 만들기 목록)을 관련 앱으로 고릅니다. 목록에 없는 앱(관리자가 들어온 남의 앱, 고칠 글의 앱)은 더합니다. */
async function loadProjects() {
  const dashboard = await getDashboard()
  projects.value = dashboard.projects.map((project) => ({
    value: project.projectId,
    text: project.name,
  }))
}

function includeProject(project: { projectId: number; name: string }) {
  if (projects.value.some((item) => item.value === project.projectId)) return
  projects.value.unshift({ value: project.projectId, text: project.name })
}

/** 고치기: 지금 글로 채웁니다. 작성자가 아니거나 종료됐거나 볼 수 없는 문의면 상세로 돌려보냅니다. */
async function loadForEdit(inquiryId: number) {
  const back = () => router.replace({ name: 'inquiry-detail', params: { inquiryId } })
  const inquiry = await getInquiry(inquiryId).catch(() => null)
  if (
    !inquiry ||
    inquiry.status === 'CLOSED' ||
    getSession().info.value?.memberId !== String(inquiry.author.memberId)
  ) {
    await back()
    return
  }
  title.value = inquiry.title
  category.value = inquiry.category
  inquiryType.value = inquiry.inquiryType
  content.value = inquiry.content
  projectId.value = inquiry.project?.projectId ?? null
  errorCode.value = inquiry.errorCode ?? ''
  errorMessage.value = inquiry.errorMessage ?? ''
  savedAttachments.value = inquiry.attachments
  attachments.value = inquiry.attachments.map(attachmentItem)
  await loadProjects().catch(() => {})
  if (inquiry.project) includeProject(inquiry.project)
  ready.value = true
}

onMounted(async () => {
  if (props.inquiryId != null) {
    await loadForEdit(props.inquiryId)
    return
  }
  const requested = Number(route.query.projectId)
  try {
    await loadProjects()
    if (Number.isInteger(requested) && requested > 0) {
      if (!projects.value.some((item) => item.value === requested)) {
        includeProject(await getProject(requested))
      }
      projectId.value = requested
      category.value = 'PLATFORM'
    }
  } catch {
    // 앱 목록을 받지 못해도 앱 없이 문의할 수 있습니다.
  }
})

async function submit() {
  submitError.value = ''
  if (!form.value?.validate()) return
  submitting.value = true
  const body = {
    inquiryType: inquiryType.value as InquiryType,
    title: title.value.trim(),
    content: content.value.trim(),
    projectId: projectId.value ?? null,
    errorCode: errorCode.value.trim() || null,
    errorMessage: errorMessage.value.trim() || null,
  }
  try {
    if (props.inquiryId != null) {
      await updateInquiry(props.inquiryId, body)
      const failed = await syncAttachments(
        props.inquiryId,
        attachments.value,
        savedAttachments.value,
      )
      notify({ text: '고쳤습니다.', color: 'success' })
      notifyAttachmentFailures(failed)
      await router.push({ name: 'inquiry-detail', params: { inquiryId: props.inquiryId } })
      return
    }
    const inquiry = await createInquiry(body)
    notify({
      text: inquiry.duplicated
        ? `이미 문의 #${inquiry.inquiryId}으로 접수돼 있습니다.`
        : `문의 #${inquiry.inquiryId}으로 접수했습니다.`,
      color: inquiry.duplicated ? 'warning' : 'success',
    })
    // 이미 있던 문의를 돌려받았으면 첨부를 그 문의에 섞지 않습니다. 필요하면 그 문의를 고쳐서 붙입니다.
    if (inquiry.duplicated && attachments.value.length) {
      notify({
        text: '첨부는 올리지 않았습니다. 그 문의의 글 고치기에서 붙여 주세요.',
        color: 'warning',
      })
    } else {
      notifyAttachmentFailures(await syncAttachments(inquiry.inquiryId, attachments.value))
    }
    await router.push({ name: 'inquiry-detail', params: { inquiryId: inquiry.inquiryId } })
  } catch (e) {
    if (e instanceof ApiError) {
      // 고친 글이 내 다른 열린 문의와 같으면(ERR-INQ-05) 그 문의 번호가 title 사유에 있습니다.
      submitError.value = (e.code === 'ERR-INQ-05' && e.fields[0]?.reason) || e.message
    } else {
      submitError.value = `문의를 ${props.inquiryId == null ? '접수하지' : '고치지'} 못했습니다. 잠시 후 다시 시도해 주세요.`
    }
  } finally {
    submitting.value = false
  }
}

/** 내용 칸에 스크린샷 · 파일을 붙여 넣으면 첨부로 더합니다. 글자 붙여 넣기는 그대로입니다. */
function onPaste(event: ClipboardEvent) {
  const files = pastedFiles(event)
  if (!files.length) return
  event.preventDefault()
  uploader.value?.add(files)
}
</script>

<template>
  <PageHeader
    v-if="inquiryId == null"
    title="문의 쓰기"
    :breadcrumbs="[{ label: '문의', to: { name: 'inquiry-list' } }]"
  />
  <PageHeader
    v-else
    title="문의 고치기"
    :breadcrumbs="[
      { label: '문의', to: { name: 'inquiry-list' } },
      { label: `문의 #${inquiryId}`, to: { name: 'inquiry-detail', params: { inquiryId } } },
    ]"
  />

  <NoticeBox tone="info" title="다른 사용자도 이 문의를 볼 수 있습니다">
    보안 사고 · 접근 통제 이상 문의는 작성자와 관리자만 봅니다. 비밀번호 · 키 · 토큰, 회사 데이터,
    로그 원문은 붙여 넣지 마세요. 이런 값이 보이는 화면이나 파일도 올리지 마세요. AI 도구에서도
    접수할 수 있습니다.
  </NoticeBox>

  <span v-if="!ready" role="status" class="sr-only">문의를 불러오는 중</span>
  <SectionCard v-else>
    <x-form ref="form" label-width="short">
      <x-form-item label="제목" required>
        <x-text-field
          v-model="title"
          :maxlength="TITLE_MAX"
          :rules="[REQUIRED]"
          placeholder="문제와 필요한 도움을 한 줄로 써 주세요."
          aria-label="제목"
        />
      </x-form-item>
      <x-form-item label="카테고리" required>
        <x-dropdown
          v-model="category"
          :items="INQUIRY_CATEGORIES"
          :rules="[REQUIRED]"
          placeholder="카테고리 선택"
          aria-label="카테고리"
        />
      </x-form-item>
      <x-form-item label="문의 유형" required>
        <x-dropdown
          v-model="inquiryType"
          :items="typeItems"
          :rules="[REQUIRED]"
          :disabled="category === null"
          placeholder="문의 유형 선택"
          aria-label="문의 유형"
        />
      </x-form-item>
      <x-form-item
        label="관련 앱"
        info="내가 담당한 앱에서 고릅니다. 앱을 만들기 전이거나 플랫폼 전체 문의면 비워 둡니다."
      >
        <x-dropdown
          v-model="projectId"
          :items="projects"
          no-select
          msg-no-select="선택 안 함(앱 만들기 전 · 플랫폼 전체)"
          placeholder="선택 안 함"
          aria-label="관련 앱"
        />
      </x-form-item>
      <x-form-item label="오류 코드" info="화면이나 AI 도구가 보여 준 오류 코드를 그대로 씁니다.">
        <x-text-field
          v-model="errorCode"
          :maxlength="ERROR_CODE_MAX"
          placeholder="예: ERR-COMMON-07"
          aria-label="오류 코드"
        />
      </x-form-item>
      <x-form-item label="오류 메시지">
        <x-text-field
          v-model="errorMessage"
          :maxlength="ERROR_MESSAGE_MAX"
          placeholder="민감정보를 뺀 메시지 한 줄"
          aria-label="오류 메시지"
        />
      </x-form-item>
      <x-form-item
        label="내용"
        required
        info="다섯 단계 머리말 뒤에 이어서 씁니다. 머리말만 두면 접수되지 않습니다."
      >
        <x-text-area
          v-model="content"
          :rows="12"
          :maxlength="CONTENT_MAX"
          counter
          :rules="[CONTENT_RULE]"
          aria-label="내용"
          @paste="onPaste"
        />
      </x-form-item>
      <x-form-item
        label="첨부파일"
        info="이미지(PNG · JPG · GIF · WebP), PDF, TXT를 합계 100MB까지 붙입니다. 스크린샷은 내용 칸에 붙여 넣어도 됩니다."
      >
        <x-file-uploader
          ref="uploader"
          v-model="attachments"
          :max-total-bytes="ATTACHMENT_MAX_BYTES"
          :extensions="ATTACHMENT_EXTENSIONS"
          :accept="ATTACHMENT_ACCEPT"
          :disabled="submitting"
          @reject="notifyRejected"
        />
      </x-form-item>
    </x-form>

    <p v-if="restricted" class="x-fc--secondary hp-fs--sm">
      보안 사고 · 접근 통제 이상 문의는 작성자와 관리자만 볼 수 있습니다.
    </p>
    <p v-if="submitError" role="alert" class="inquiry-new__error">{{ submitError }}</p>

    <x-action-bar>
      <x-button
        text="취소"
        :to="
          inquiryId == null
            ? { name: 'inquiry-list' }
            : { name: 'inquiry-detail', params: { inquiryId } }
        "
      />
      <x-button
        shape="solid"
        color="primary"
        :icon="submitting ? 'loading-01' : inquiryId == null ? 'send-01' : 'save-01'"
        :text="inquiryId == null ? '접수' : '저장'"
        :disabled="submitting"
        @click="submit"
      />
    </x-action-bar>
  </SectionCard>
</template>

<style scoped>
.inquiry-new__error {
  color: var(--x-color-fg-error);
}
</style>
