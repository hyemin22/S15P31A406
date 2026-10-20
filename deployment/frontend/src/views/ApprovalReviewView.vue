<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { CheckIcon, ExternalLinkIcon, TriangleAlertIcon } from '@lucide/vue'
import type { ApprovalDetail, ReviewDecision } from '@/api/approval'
import { decide, getApproval } from '@/api/approval'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import { Button } from '@/components/ui/button'
import { Textarea } from '@/components/ui/textarea'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'

const props = defineProps<{
  publishRequestId: number
}>()

// 서버(ReviewRequest)와 같은 의견 길이 제한
const COMMENT_MAX_LENGTH = 2000

// 다른 승인자가 먼저 판정한 요청에 판정을 보내면 받는 오류 코드(409)
const ALREADY_DECIDED = 'ERR-APR-01'

const detail = ref<ApprovalDetail | null>(null)
const loaded = ref(false)
const comment = ref('')
const submitting = ref<ReviewDecision | null>(null)
const errorMessage = ref('')
const commentInvalid = ref(false)

const isPending = computed(() => detail.value?.status === 'PENDING')

const breadcrumbs = computed(() => [
  {
    label: '배포 승인',
    to: { name: 'approval-list', query: isPending.value ? {} : { tab: 'decided' } },
  },
])

const dataSourceText = computed(() => {
  const sources = detail.value?.dataSources ?? []
  if (sources.length === 0) {
    return '없음'
  }
  return sources.map((source) => (source.isNew ? `${source.name} (신규)` : source.name)).join(', ')
})

async function submit(decision: ReviewDecision) {
  if (!detail.value) {
    return
  }
  const publishRequestId = detail.value.publishRequestId
  const reason = comment.value.trim()
  if (decision !== 'APPROVE' && reason === '') {
    commentInvalid.value = true
    errorMessage.value = '보완 요청과 반려는 의견을 적어야 합니다.'
    return
  }

  commentInvalid.value = false
  errorMessage.value = ''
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
    if (error instanceof ApiError && error.code === ALREADY_DECIDED) {
      // 다른 승인자가 먼저 판정했습니다. 상세를 다시 불러와 그 판정을 보여 줍니다.
      detail.value = (await getApproval(publishRequestId)) ?? detail.value
    }
    errorMessage.value =
      error instanceof ApiError ? error.message : '판정을 저장하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = null
  }
}

onMounted(async () => {
  detail.value = await getApproval(props.publishRequestId)
  loaded.value = true
})
</script>

<template>
  <template v-if="detail">
    <PageHeader :title="`${detail.appName} ${detail.version}`" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="text-caption text-muted-foreground">
          {{ detail.requester.name }} · {{ formatDateTime(detail.requestedAt) }} 요청
        </p>
      </template>
      <template v-if="isPending" #actions>
        <Button as-child variant="secondary" size="lg">
          <a :href="detail.devUrl" target="_blank" rel="noopener noreferrer">
            <ExternalLinkIcon aria-hidden="true" />
            확인용 주소 열기
          </a>
        </Button>
      </template>
    </PageHeader>

    <div class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <div class="flex flex-col gap-4">
        <SectionCard title="요청 내용">
          <dl class="grid grid-cols-[96px_minmax(0,1fr)]">
            <dt class="border-b py-2.5 text-muted-foreground">변경 내역</dt>
            <dd class="border-b py-2.5 whitespace-pre-line">{{ detail.changeLog }}</dd>
            <dt class="border-b py-2.5 text-muted-foreground">사용 데이터</dt>
            <dd class="border-b py-2.5">{{ dataSourceText }}</dd>
            <!-- 공개 배포는 회사 계정으로 로그인한 사내 사용자 누구나 쓸 수 있습니다(기능 명세). -->
            <dt class="border-b py-2.5 text-muted-foreground">인증</dt>
            <dd class="border-b py-2.5">회사 계정(SSO)</dd>
            <dt class="py-2.5 text-muted-foreground">공개 범위</dt>
            <dd class="py-2.5">사내 전체</dd>
          </dl>
        </SectionCard>

        <SectionCard title="AI 코드 검수">
          <template #actions>
            <StatusBadge tone="neutral">참고 · 배포 영향 없음</StatusBadge>
          </template>
          <p v-if="detail.aiReviewComments === null" class="text-muted-foreground">
            AI 코드 검수를 하지 않았습니다.
          </p>
          <p v-else-if="detail.aiReviewComments.length === 0" class="text-muted-foreground">
            지적 사항이 없습니다.
          </p>
          <ul v-else class="flex flex-col gap-2">
            <li
              v-for="reviewComment in detail.aiReviewComments"
              :key="reviewComment"
              class="flex gap-2"
            >
              <TriangleAlertIcon class="mt-1 size-4 shrink-0 text-warning" aria-hidden="true" />
              {{ reviewComment }}
            </li>
          </ul>
        </SectionCard>
      </div>

      <div class="flex flex-col gap-4">
        <SectionCard title="검사 결과">
          <ul class="flex flex-col gap-2">
            <li v-for="check in detail.checks" :key="check.summary" class="flex gap-2">
              <CheckIcon
                v-if="check.result === 'PASSED'"
                class="mt-1 size-4 shrink-0 text-success"
                aria-label="통과"
              />
              <TriangleAlertIcon
                v-else
                class="mt-1 size-4 shrink-0 text-warning"
                aria-label="참고"
              />
              {{ check.summary }}
            </li>
          </ul>
        </SectionCard>

        <SectionCard v-if="isPending" title="판정" body-class="gap-2">
          <label for="review-comment" class="font-bold">
            의견
            <span class="text-caption font-normal text-muted-foreground">
              보완 요청·반려 시 필수
            </span>
          </label>
          <Textarea
            id="review-comment"
            v-model="comment"
            :maxlength="COMMENT_MAX_LENGTH"
            :aria-invalid="commentInvalid || undefined"
            aria-describedby="review-error"
            class="min-h-20 text-body"
          />
          <p id="review-error" role="alert" class="min-h-5 text-caption text-danger">
            {{ errorMessage }}
          </p>
          <div class="flex flex-wrap justify-end gap-2">
            <Button
              variant="outline"
              class="border-destructive text-destructive hover:bg-destructive/10 hover:text-destructive"
              :disabled="submitting !== null"
              @click="submit('REJECT')"
            >
              반려
            </Button>
            <Button
              variant="secondary"
              :disabled="submitting !== null"
              @click="submit('REQUEST_CHANGES')"
            >
              보완 요청
            </Button>
            <Button :disabled="submitting !== null" @click="submit('APPROVE')">승인</Button>
          </div>
        </SectionCard>

        <SectionCard v-else title="판정">
          <div class="flex flex-wrap items-center gap-2">
            <ApprovalStatusBadge :status="detail.status" />
            <span v-if="detail.reviewer" class="text-caption text-muted-foreground">
              {{ detail.reviewer.name
              }}<template v-if="detail.closedAt"> · {{ formatDateTime(detail.closedAt) }}</template>
            </span>
          </div>
          <p class="whitespace-pre-line">{{ detail.reviewerComment ?? '의견 없음' }}</p>
          <p v-if="errorMessage" role="status" class="text-caption text-muted-foreground">
            {{ errorMessage }}
          </p>
        </SectionCard>
      </div>
    </div>
  </template>

  <template v-else-if="loaded">
    <PageHeader title="요청을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="text-muted-foreground">
      삭제되었거나 잘못된 주소입니다.
      <RouterLink :to="{ name: 'approval-list' }" class="text-primary hover:underline">
        배포 승인 목록으로 돌아가기
      </RouterLink>
    </p>
  </template>
</template>
