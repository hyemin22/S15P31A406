<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { ExternalLinkIcon } from '@lucide/vue'
import type { ApprovalDetail, ReviewDecision } from '@/api/approval'
import { decide, getApproval } from '@/api/approval'
import { ApiError } from '@/api/http'
import { imageVersion } from '@/api/publishRequest'
import { formatDateTime } from '@/lib/format'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Textarea } from '@/components/ui/textarea'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'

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
/** 승인하지 않을 데이터 소스. 체크를 풀면 여기에 들어갑니다. */
const excludedIds = ref<number[]>([])

const isPending = computed(() => detail.value?.status === 'PENDING')

const breadcrumbs = computed(() => [
  {
    label: '배포 승인',
    to: { name: 'approval-list', query: isPending.value ? {} : { tab: 'decided' } },
  },
])

const title = computed(() =>
  detail.value ? `${detail.value.projectName} ${imageVersion(detail.value.imageName)}` : '',
)

const newDataSourceCount = computed(
  () => detail.value?.dataSources.filter((source) => source.isNew).length ?? 0,
)

function toggleDataSource(dataSourceId: number, checked: boolean | 'indeterminate') {
  excludedIds.value =
    checked === true
      ? excludedIds.value.filter((id) => id !== dataSourceId)
      : [...excludedIds.value, dataSourceId]
}

async function reload(publishRequestId: number) {
  detail.value = (await getApproval(publishRequestId).catch(() => null)) ?? detail.value
}

async function submit(decision: ReviewDecision) {
  if (!detail.value) {
    return
  }
  const publishRequestId = detail.value.publishRequestId
  const reason = comment.value.trim()
  const excluded = decision === 'APPROVE' ? excludedIds.value : []
  if (decision !== 'APPROVE' && reason === '') {
    commentInvalid.value = true
    errorMessage.value = '보완 요청과 반려는 의견을 적어야 합니다.'
    return
  }
  if (excluded.length > 0 && reason === '') {
    commentInvalid.value = true
    errorMessage.value = '데이터 소스를 제외하고 승인하려면 의견을 적어야 합니다.'
    return
  }

  commentInvalid.value = false
  errorMessage.value = ''
  submitting.value = decision
  try {
    const result = await decide(publishRequestId, decision, reason || undefined, excluded)
    detail.value = {
      ...detail.value,
      status: result.status,
      reviewer: result.reviewer,
      reviewerComment: result.reviewerComment,
      closedAt: result.closedAt,
    }
    // 제외한 데이터 소스가 반영된 상세를 다시 불러옵니다.
    await reload(publishRequestId)
  } catch (error) {
    if (error instanceof ApiError && error.code === ALREADY_DECIDED) {
      // 다른 승인자가 먼저 판정했습니다. 상세를 다시 불러와 그 판정을 보여 줍니다.
      await reload(publishRequestId)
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
    <PageHeader :title="title" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="text-caption text-muted-foreground">
          {{ detail.requester.name }} · {{ formatDateTime(detail.requestedAt) }} 요청
        </p>
      </template>
      <template v-if="isPending" #actions>
        <Button as-child variant="secondary" size="lg">
          <a :href="detail.devServiceUrl" target="_blank" rel="noopener noreferrer">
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
            <dt class="border-b py-2.5 text-muted-foreground">공개</dt>
            <dd class="border-b py-2.5">{{ detail.firstRelease ? '최초 배포' : '업데이트' }}</dd>
            <!-- 공개 배포는 회사 계정으로 로그인한 사내 사용자 누구나 쓸 수 있습니다(기능 명세). -->
            <dt class="border-b py-2.5 text-muted-foreground">인증</dt>
            <dd class="border-b py-2.5">회사 계정(SSO)</dd>
            <dt class="py-2.5 text-muted-foreground">공개 범위</dt>
            <dd class="py-2.5">사내 전체</dd>
          </dl>
        </SectionCard>

        <SectionCard title="사용 데이터">
          <template v-if="newDataSourceCount > 0" #actions>
            <StatusBadge tone="warning">데이터 +{{ newDataSourceCount }}</StatusBadge>
          </template>
          <p v-if="detail.dataSources.length === 0" class="text-muted-foreground">
            요청한 데이터 소스가 없습니다.
          </p>
          <template v-else>
            <p v-if="isPending" class="text-caption text-muted-foreground">
              요청된 데이터 소스와 권한을 모두 확인합니다. 승인하지 않을 데이터 소스는 체크를 풀고
              의견에 이유를 적어 주세요.
            </p>
            <ul class="flex flex-col gap-3" aria-label="요청된 데이터 소스">
              <li
                v-for="source in detail.dataSources"
                :key="source.dataSourceId"
                class="flex items-start gap-3"
              >
                <Checkbox
                  v-if="isPending"
                  :id="`review-data-source-${source.dataSourceId}`"
                  :model-value="!excludedIds.includes(source.dataSourceId)"
                  :aria-label="`${source.displayName} 승인`"
                  class="mt-1"
                  @update:model-value="toggleDataSource(source.dataSourceId, $event)"
                />
                <DataSourceSummary
                  :data-source="source"
                  :is-new="source.isNew"
                  :excluded="
                    isPending ? excludedIds.includes(source.dataSourceId) : source.excluded
                  "
                />
              </li>
            </ul>
          </template>
        </SectionCard>
      </div>

      <div class="flex flex-col gap-4">
        <SectionCard title="검사 결과">
          <!-- 검사 결과와 AI 코드 검수 결과는 파이프라인 결과 연동(DEP-08) 뒤에 이 카드에 보여 줍니다. -->
          <p class="text-muted-foreground">아직 검사 결과를 받지 않았습니다.</p>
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
