<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import type { ApprovalDetail, ReviewDecision } from '@/api/approval'
import {
  APPROVAL_BLOCK_REASONS,
  decide,
  getApproval,
  isAppDatabaseStep,
  promotionFailureLabel,
  rescanSecurity,
} from '@/api/approval'
import { ApiError } from '@/api/http'
import { imageVersion } from '@/api/publishRequest'
import { accessScopeLines } from '@/api/accessScope'
import { formatDateTime } from '@/lib/format'
import type { XRule } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import TrivyResultCard from '@/components/approval/TrivyResultCard.vue'
import RagResultCard from '@/components/approval/RagResultCard.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  publishRequestId: number
}>()

// 서버(ReviewRequest)와 같은 의견 길이 제한
const COMMENT_MAX_LENGTH = 2000

// 다른 승인자가 먼저 판정한 요청에 판정을 보내면 받는 오류 코드(409)
const ALREADY_DECIDED = 'ERR-APR-01'
// 보안 검사 결과가 나오기 전이거나 검사하지 못한 요청을 승인하면 받는 오류 코드(409)
const SECURITY_REVIEW_NOT_READY = 'ERR-APR-03'
// 보안 검사(Trivy)가 실패 기준에 해당하는 요청을 승인하면 받는 오류 코드(409)
const SECURITY_SCAN_FAILED = 'ERR-APR-05'

const detail = ref<ApprovalDetail | null>(null)
const loaded = ref(false)
const comment = ref('')
const submitting = ref<ReviewDecision | null>(null)
const errorMessage = ref('')
const commentInvalid = ref(false)
const rescanning = ref(false)
const rescanMessage = ref('')
const reviewForm = ref<{ validate: () => boolean; resetValidation: () => void } | null>(null)

const COMMENT_REQUIRED = '보완 요청은 의견을 적어야 합니다.'
const SAVE_FAILED = '판정을 저장하지 못했습니다. 다시 시도해 주세요.'
const PUBLISH_REVERTED =
  '승인을 반영하지 못해 승인 대기로 되돌렸습니다. 잠시 뒤 다시 승인해 주세요. 계속 실패하면 관리자에게 문의해 주세요.'
/** 승인을 반영(앱 DB를 쓰면 공개 DB 전환까지)하는 중인 요청을 다시 읽는 간격 */
const PROMOTION_POLL_MS = 5000
/** 보안 검사(Trivy) 결과를 기다리는 요청을 다시 읽는 간격 */
const SCAN_POLL_MS = 10000
/** 의견 없이 보완 요청을 누른 뒤에만 입력란에 오류를 보여 줍니다. 의견을 적으면 오류가 사라집니다. */
const commentRules: XRule[] = [
  (value) => (commentInvalid.value && !String(value ?? '').trim() ? COMMENT_REQUIRED : true),
]

const isPending = computed(() => detail.value?.status === 'PENDING')

/** 승인을 반영하는 중에 보여 줄 문구. 앱 DB를 쓰는 앱은 공개 DB를 복제 · 마이그레이션하는 동안 더 오래 걸립니다. */
const promotingMessage = computed(() =>
  isAppDatabaseStep(detail.value?.promotionStep)
    ? '공개 DB를 복제 · 마이그레이션하고 새 버전을 띄우는 중입니다. 끝나면 승인으로 바뀌고 요청자에게 알립니다.'
    : '데이터 권한을 받은 새 버전을 띄우는 중입니다. 다 뜨면 공개 주소를 바꾸고 승인으로 바뀌며 요청자에게 알립니다.',
)

const breadcrumbs = computed(() => [
  {
    label: '배포 승인',
    to: { name: 'approval-list', query: isPending.value ? {} : { tab: 'decided' } },
  },
])

const title = computed(() =>
  detail.value ? `${detail.value.projectName} ${imageVersion(detail.value.imageName)}` : '',
)

/** 보안 검사 결과가 나오기 전이거나 검사하지 못했거나 Trivy가 실패 기준에 해당해 승인할 수 없는 까닭(ADR 0047). 보완 요청은 막지 않습니다. */
const approvalBlockReason = computed(() =>
  detail.value?.approvalBlock ? APPROVAL_BLOCK_REASONS[detail.value.approvalBlock] : '',
)

const TRIVY_SUMMARY = {
  PASS: { tone: 'success', text: '취약점 없음' },
  WARN: { tone: 'warning', text: '경고' },
  FAIL: { tone: 'danger', text: '실패 기준 해당' },
  ERROR: { tone: 'danger', text: '검사하지 못함' },
} as const satisfies Record<string, { tone: StatusTone; text: string }>

/** 판정 카드에서 한눈에 보는 보안 검사 결과. 실패 기준 해당 · 확인 필요는 빨간 배지입니다. */
const securitySummary = computed(() => {
  const request = detail.value
  if (!request) {
    return []
  }
  const trivy = request.trivyResult
  const rag = request.ragResult
  const items: { label: string; tone: StatusTone; text: string }[] = [
    {
      label: '보안 검사(Trivy)',
      ...(trivy ? TRIVY_SUMMARY[trivy.status] : { tone: 'info', text: '검사 중' }),
    },
  ]
  if (rag) {
    items.push({
      label: '거버넌스 보안 검사',
      tone: rag.status === 'FAIL' ? 'danger' : 'success',
      text: rag.status === 'FAIL' ? '확인 필요' : '통과',
    })
  } else if (request.approvalBlock === 'RAG_MISSING') {
    items.push({ label: '거버넌스 보안 검사', tone: 'warning', text: '결과 없음' })
  }
  return items
})

const newDataSourceCount = computed(
  () => detail.value?.dataSources.filter((source) => source.isNew).length ?? 0,
)

async function reload(publishRequestId: number) {
  detail.value = (await getApproval(publishRequestId).catch(() => null)) ?? detail.value
}

async function submit(decision: ReviewDecision) {
  if (!detail.value) {
    return
  }
  const publishRequestId = detail.value.publishRequestId
  const reason = comment.value.trim()
  if (decision !== 'APPROVE' && reason === '') {
    commentInvalid.value = true
    errorMessage.value = COMMENT_REQUIRED
    reviewForm.value?.validate()
    return
  }

  commentInvalid.value = false
  errorMessage.value = ''
  reviewForm.value?.resetValidation()
  submitting.value = decision
  try {
    const result = await decide(publishRequestId, decision, reason || undefined)
    detail.value = {
      ...detail.value,
      status: result.status,
      reviewer: result.reviewer,
      reviewerComment: result.reviewerComment,
      closedAt: result.closedAt,
    }
  } catch (error) {
    if (!(error instanceof ApiError)) {
      // 응답을 받지 못했어도 서버는 판정을 저장했을 수 있습니다(S15P31A406-512). 상세를 다시 읽어 저장됐으면 그 판정을 보여 줍니다.
      await reload(publishRequestId)
      if (!isPending.value) {
        return
      }
      errorMessage.value = SAVE_FAILED
      return
    }
    if (
      error.code === ALREADY_DECIDED ||
      error.code === SECURITY_REVIEW_NOT_READY ||
      error.code === SECURITY_SCAN_FAILED
    ) {
      // 다른 승인자가 먼저 판정했거나 보안 검사 결과가 바뀌었습니다. 상세를 다시 불러와 보여 줍니다.
      await reload(publishRequestId)
    }
    errorMessage.value = error.message
  } finally {
    submitting.value = null
  }
}

/** 보안 검사 다시 하기(APR-06). 결과는 몇 분 뒤 이 화면이 다시 읽어 보여 줍니다. */
async function rescan() {
  if (!detail.value || rescanning.value) {
    return
  }
  const publishRequestId = detail.value.publishRequestId
  rescanning.value = true
  rescanMessage.value = ''
  try {
    await rescanSecurity(publishRequestId)
    rescanMessage.value = '보안 검사를 다시 시작했습니다. 결과가 나오면 이 화면에 보여 줍니다.'
  } catch (error) {
    rescanMessage.value =
      error instanceof ApiError
        ? error.message
        : '보안 검사를 다시 시작하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    await reload(publishRequestId)
    rescanning.value = false
  }
}

// 승인을 반영하는 중이거나 보안 검사 결과를 기다리면 끝날 때까지 상세를 다시 읽습니다.
let pollTimer: ReturnType<typeof setTimeout> | undefined
watch(
  () => [detail.value?.status, detail.value?.approvalBlock, detail.value?.trivyResult] as const,
  ([status, block], [previousStatus]) => {
    clearTimeout(pollTimer)
    if (!detail.value) {
      return
    }
    if (previousStatus === 'PROMOTING' && status === 'PENDING') {
      // 앱 DB 전환이 없는 승인을 반영하지 못하면 서버가 승인 대기로 되돌립니다.
      errorMessage.value = PUBLISH_REVERTED
    }
    const publishRequestId = detail.value.publishRequestId
    if (status === 'PROMOTING') {
      pollTimer = setTimeout(() => reload(publishRequestId), PROMOTION_POLL_MS)
    } else if (status === 'PENDING' && block === 'TRIVY_RUNNING') {
      pollTimer = setTimeout(() => reload(publishRequestId), SCAN_POLL_MS)
    }
  },
)
onBeforeUnmount(() => clearTimeout(pollTimer))

onMounted(async () => {
  detail.value = await getApproval(props.publishRequestId)
  loaded.value = true
})
</script>

<template>
  <template v-if="detail">
    <PageHeader :title="title" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="approval-review__caption">
          {{ detail.requester.name }} · {{ formatDateTime(detail.requestedAt) }} 요청
        </p>
      </template>
      <template v-if="isPending" #actions>
        <x-button
          icon="link-external-01"
          text="확인용 주소 열기"
          :href="detail.devServiceUrl"
          target="_blank"
        />
      </template>
    </PageHeader>

    <div class="approval-review__grid">
      <div class="approval-review__column">
        <SectionCard title="요청 내용">
          <NoticeBox
            v-if="detail.sameVersion"
            title="코드는 공개된 버전과 같습니다"
            data-testid="same-version-notice"
          >
            <p class="hp-fs--sm">
              공개 범위 · 사용 데이터만 바뀌어 심사합니다. 승인하면 운영 중인 화면과 공개 DB는
              그대로 두고 공개 범위와 데이터 권한만 바꿉니다. 중지된 앱은 이 버전으로 다시
              운영됩니다.
            </p>
          </NoticeBox>
          <dl class="approval-review__facts">
            <dt>변경 내역</dt>
            <dd class="hp-pre">{{ detail.changeLog }}</dd>
            <dt>공개</dt>
            <dd>
              {{
                detail.firstRelease
                  ? '최초 배포'
                  : detail.sameVersion
                    ? '같은 버전(코드 변경 없음)'
                    : '업데이트'
              }}
            </dd>
            <dt>인증</dt>
            <dd>회사 계정(SSO)</dd>
            <!-- 공개 주소를 열 수 있는 대상. 승인자·관리자·담당 현업자는 공개 범위와 상관없이 열 수 있습니다. -->
            <dt>공개 범위</dt>
            <dd data-testid="access-scope">
              <p v-for="line in accessScopeLines(detail.accessScope)" :key="line">{{ line }}</p>
            </dd>
          </dl>
        </SectionCard>

        <SectionCard title="사용 데이터">
          <template v-if="newDataSourceCount > 0" #actions>
            <StatusBadge tone="warning">데이터 +{{ newDataSourceCount }}</StatusBadge>
          </template>
          <p v-if="detail.dataSources.length === 0" class="approval-review__muted">
            요청한 데이터 소스가 없습니다.
          </p>
          <template v-else>
            <p v-if="isPending" class="approval-review__caption">
              요청된 데이터 소스와 권한을 모두 확인합니다. 하나라도 허용할 수 없으면 승인하지 말고
              보완 요청으로 이유를 알려 주세요.
            </p>
            <ul class="approval-review__sources" aria-label="요청된 데이터 소스">
              <li v-for="source in detail.dataSources" :key="source.dataSourceId">
                <DataSourceSummary :data-source="source" :is-new="source.isNew" />
              </li>
            </ul>
          </template>
        </SectionCard>

        <TrivyResultCard
          :result="detail.trivyResult"
          :pending="isPending"
          :rescanning="rescanning"
          @rescan="rescan"
        />
        <RagResultCard
          :result="detail.ragResult"
          :missing="detail.approvalBlock === 'RAG_MISSING'"
          :pending="isPending"
          :rescanning="rescanning"
          @rescan="rescan"
        />
      </div>

      <div class="approval-review__column">
        <SectionCard v-if="isPending" title="판정">
          <ul class="approval-review__security" aria-label="보안 검사 결과">
            <li v-for="item in securitySummary" :key="item.label">
              <span class="approval-review__caption">{{ item.label }}</span>
              <StatusBadge :tone="item.tone">{{ item.text }}</StatusBadge>
            </li>
          </ul>
          <p v-if="rescanMessage" role="status" class="approval-review__caption">
            {{ rescanMessage }}
          </p>
          <x-form ref="reviewForm" label-width="tiny">
            <x-form-item>
              <template #label>
                <span class="approval-review__label"
                  >의견<span class="approval-review__label-note">보완 요청 시 필수</span></span
                >
              </template>
              <x-text-area
                v-model="comment"
                :maxlength="COMMENT_MAX_LENGTH"
                :rows="4"
                :rules="commentRules"
              />
            </x-form-item>
          </x-form>
          <!-- 의견을 비운 보완 요청은 입력란 아래 오류로 보여 주므로, 같은 문구는 화면 읽기 프로그램에만 알립니다. -->
          <p
            id="review-error"
            role="alert"
            class="approval-review__error"
            :class="{ 'sr-only': commentInvalid }"
          >
            {{ errorMessage }}
          </p>
          <x-box auto-layout="row" justify="end" contents-gap="small" wrap>
            <x-button
              text="보완 요청"
              :disabled="submitting !== null"
              @click="submit('REQUEST_CHANGES')"
            />
            <DisabledReasonButton v-if="approvalBlockReason" :reason="approvalBlockReason">
              승인
            </DisabledReasonButton>
            <x-button
              v-else
              shape="solid"
              color="primary"
              text="승인"
              :disabled="submitting !== null"
              @click="submit('APPROVE')"
            />
          </x-box>
          <p
            v-if="approvalBlockReason"
            class="approval-review__caption"
            data-testid="approval-block-reason"
          >
            {{ approvalBlockReason }}
          </p>
        </SectionCard>

        <SectionCard v-else title="판정">
          <x-box auto-layout="row" align="center" contents-gap="small" wrap>
            <ApprovalStatusBadge :status="detail.status" />
            <span v-if="detail.reviewer" class="approval-review__caption">
              {{ detail.reviewer.name
              }}<template v-if="detail.closedAt"> · {{ formatDateTime(detail.closedAt) }}</template>
            </span>
          </x-box>
          <p class="hp-pre">{{ detail.reviewerComment ?? '의견 없음' }}</p>
          <x-box
            v-if="detail.status === 'PROMOTING'"
            auto-layout="row"
            align="center"
            contents-gap="small"
          >
            <x-spinner size="md" label="승인을 반영하는 중" />
            <p class="approval-review__caption">{{ promotingMessage }}</p>
          </x-box>
          <template v-if="detail.status === 'PROMOTION_FAILED'">
            <p class="approval-review__failure">
              {{ promotionFailureLabel(detail.promotionStep) }}
            </p>
            <p class="approval-review__caption">
              공개 중인 버전과 공개 DB, 확인용 배포는 그대로입니다. 요청자가 고친 뒤 공개 요청을
              새로 올립니다.
            </p>
            <p v-if="detail.promotionError" class="hp-pre approval-review__promotion-error">
              {{ detail.promotionError }}
            </p>
          </template>
          <p v-if="errorMessage" role="status" class="approval-review__caption">
            {{ errorMessage }}
          </p>
        </SectionCard>
      </div>
    </div>
  </template>

  <template v-else-if="loaded">
    <PageHeader title="요청을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="approval-review__muted">
      삭제되었거나 잘못된 주소입니다.
      <RouterLink :to="{ name: 'approval-list' }" class="approval-review__link">
        배포 승인 목록으로 돌아가기
      </RouterLink>
    </p>
  </template>

  <LoadingRegion v-else label="요청을 불러오는 중">
    <SkeletonPageHeader action />
    <div class="approval-review__grid">
      <SkeletonCard :lines="4" />
      <SkeletonCard :lines="3" />
    </div>
  </LoadingRegion>
</template>

<style scoped>
.approval-review__grid {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-md);
}
@media (min-width: 1024px) {
  .approval-review__grid {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  }
}
.approval-review__column {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-width: 0;
}
.approval-review__caption {
  color: var(--x-color-fg-secondary);
}
.approval-review__muted {
  color: var(--x-color-fg-secondary);
}
.approval-review__facts {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
}
.approval-review__facts dt,
.approval-review__facts dd {
  padding: var(--x-spacing-sm) 0;
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
}
.approval-review__facts dt {
  color: var(--x-color-fg-secondary);
}
.approval-review__facts dt:last-of-type,
.approval-review__facts dd:last-of-type {
  border-bottom: 0;
}
.approval-review__sources {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.approval-review__label {
  display: flex;
  flex-direction: column;
}
.approval-review__label-note {
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  font-weight: 400;
  line-height: 16px;
}
.approval-review__error {
  min-height: 20px;
  color: var(--x-color-fg-error);
}
.approval-review__link {
  color: var(--x-color-fg-primary);
}
.approval-review__link:hover {
  text-decoration: underline;
}
.approval-review__failure {
  color: var(--x-color-fg-error);
  font-weight: 600;
}
.approval-review__security {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.approval-review__security li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.approval-review__promotion-error {
  max-height: 320px;
  overflow: auto;
  font-family: monospace;
  font-size: 12px;
}
</style>
