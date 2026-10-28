<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CheckIcon, ExternalLinkIcon, XIcon } from '@lucide/vue'
import type { PublishRequestDetail } from '@/api/publishRequest'
import { cancelPublishRequest, getPublishRequest, imageVersion } from '@/api/publishRequest'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import { Skeleton } from '@/components/ui/skeleton'
import SectionCard from '@/components/common/SectionCard.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'

const props = defineProps<{
  publishRequestId: number
}>()

// 승인자가 먼저 판정해서 취소할 수 없을 때 받는 오류 코드(409)
const NOT_CANCELABLE = 'ERR-DEP-05'

type StepState = 'done' | 'current' | 'stopped' | 'todo'

interface Step {
  label: string
  detail: string | null
  state: StepState
}

const detail = ref<PublishRequestDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')
const confirming = ref(false)
const canceling = ref(false)
const errorMessage = ref('')
const statusMessage = ref('')

const isPending = computed(() => detail.value?.status === 'PENDING')

/** 위치 표시. 공개 요청 화면처럼 앱 만들기에서 시작하고, 요청을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() =>
  appSubpageBreadcrumbs(
    detail.value ? { projectId: detail.value.projectId, name: detail.value.projectName } : null,
  ),
)

/** 요청 › 배포 승인 › 공개. 보완 요청·취소(지난 기록의 반려도)는 배포 승인 단계에서 멈춥니다. */
const steps = computed<Step[]>(() => {
  const request = detail.value
  if (!request) {
    return []
  }
  const closedAt = request.closedAt ? formatDateTime(request.closedAt) : ''
  const reviewer = request.reviewer?.name ?? ''
  const review: Step = (() => {
    switch (request.status) {
      case 'PENDING':
        return { label: '배포 승인', detail: '심사 중', state: 'current' }
      case 'APPROVED':
        return { label: '배포 승인', detail: reviewer, state: 'done' }
      case 'CHANGE_REQUIRED':
        return { label: '보완 요청', detail: `${reviewer} · ${closedAt}`, state: 'stopped' }
      case 'REJECTED':
        return { label: '반려', detail: `${reviewer} · ${closedAt}`, state: 'stopped' }
      case 'CANCELED':
        return { label: '요청 취소', detail: closedAt, state: 'stopped' }
    }
  })()
  return [
    { label: '요청', detail: formatDateTime(request.requestedAt), state: 'done' },
    review,
    {
      label: '공개',
      detail: request.status === 'APPROVED' ? closedAt : null,
      state: request.status === 'APPROVED' ? 'done' : 'todo',
    },
  ]
})

const reviewerOpinion = computed(() => {
  const request = detail.value
  if (!request || request.status === 'PENDING') {
    return '아직 없습니다.'
  }
  if (request.status === 'CANCELED') {
    return '요청을 취소해 심사하지 않았습니다.'
  }
  return request.reviewerComment ?? '의견 없음'
})

async function load() {
  try {
    detail.value = await getPublishRequest(props.publishRequestId)
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      notFound.value = true
    } else {
      loadError.value =
        error instanceof ApiError
          ? error.message
          : '요청을 불러오지 못했습니다. 다시 시도해 주세요.'
    }
  }
}

async function cancel() {
  if (!detail.value) {
    return
  }
  errorMessage.value = ''
  statusMessage.value = ''
  canceling.value = true
  try {
    detail.value = await cancelPublishRequest(detail.value.publishRequestId)
  } catch (error) {
    if (error instanceof ApiError && error.code === NOT_CANCELABLE) {
      // 승인자가 먼저 판정했으므로 최신 상태를 다시 불러와 보여 줍니다.
      statusMessage.value = error.message
      await load()
    } else {
      errorMessage.value =
        error instanceof ApiError
          ? error.message
          : '요청을 취소하지 못했습니다. 다시 시도해 주세요.'
    }
  } finally {
    canceling.value = false
    confirming.value = false
  }
}

const STEP_CIRCLE: Record<StepState, string> = {
  done: 'bg-primary text-primary-foreground',
  current: 'border-2 border-primary bg-card text-primary',
  stopped: 'bg-muted text-muted-foreground',
  todo: 'border bg-card text-muted-foreground',
}

onMounted(load)
</script>

<template>
  <template v-if="detail">
    <PageHeader title="공개 요청 현황" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="text-caption text-muted-foreground">
          {{ detail.projectName }} · 버전 {{ imageVersion(detail.imageName) }} ·
          {{ formatDateTime(detail.requestedAt) }}
        </p>
      </template>
      <template #actions>
        <div class="flex flex-wrap items-center justify-end gap-2">
          <ApprovalStatusBadge :status="detail.status" />
          <template v-if="isPending && !confirming">
            <Button variant="secondary" size="lg" @click="confirming = true">요청 취소</Button>
          </template>
          <template v-else-if="isPending">
            <span class="text-caption">요청을 취소할까요?</span>
            <Button variant="destructive" :disabled="canceling" @click="cancel">취소하기</Button>
            <Button variant="outline" :disabled="canceling" @click="confirming = false">
              돌아가기
            </Button>
          </template>
        </div>
      </template>
    </PageHeader>

    <p v-if="statusMessage" role="status" class="text-caption text-muted-foreground">
      {{ statusMessage }}
    </p>
    <p v-if="errorMessage" role="alert" class="text-caption text-danger">{{ errorMessage }}</p>

    <SectionCard>
      <ol class="grid grid-cols-3" aria-label="진행 단계">
        <li
          v-for="(step, index) in steps"
          :key="index"
          class="flex flex-col items-center gap-1 text-center"
          :aria-current="step.state === 'current' ? 'step' : undefined"
        >
          <div class="relative flex w-full justify-center">
            <span
              v-if="index > 0"
              :class="
                cn(
                  'absolute top-1/2 right-1/2 -left-1/2 h-0.5 -translate-y-1/2',
                  step.state === 'todo' ? 'bg-border' : 'bg-primary',
                )
              "
              aria-hidden="true"
            />
            <span
              :class="
                cn(
                  'relative z-10 grid size-9 place-items-center rounded-full text-caption font-medium',
                  STEP_CIRCLE[step.state],
                )
              "
              aria-hidden="true"
            >
              <CheckIcon v-if="step.state === 'done'" class="size-4" />
              <XIcon v-else-if="step.state === 'stopped'" class="size-4" />
              <template v-else>{{ index + 1 }}</template>
            </span>
          </div>
          <span :class="cn('mt-1 font-bold', step.state === 'current' && 'text-primary')">
            {{ step.label }}
          </span>
          <span v-if="step.detail" class="text-caption text-muted-foreground">
            {{ step.detail }}
          </span>
        </li>
      </ol>
    </SectionCard>

    <div class="grid items-start gap-4 lg:grid-cols-2">
      <SectionCard title="제출 내용">
        <dl class="grid grid-cols-[96px_minmax(0,1fr)]">
          <dt class="border-b py-2.5 text-muted-foreground">변경 내역</dt>
          <dd class="border-b py-2.5 whitespace-pre-line">{{ detail.changeLog }}</dd>
          <dt class="border-b py-2.5 text-muted-foreground">사용 데이터</dt>
          <dd class="border-b py-2.5">
            <span v-if="detail.dataSources.length === 0">없음</span>
            <ul v-else class="flex flex-col gap-2" aria-label="요청한 데이터 소스">
              <li v-for="source in detail.dataSources" :key="source.dataSourceId">
                <DataSourceSummary :data-source="source" :is-new="source.isNew" />
              </li>
            </ul>
          </dd>
          <dt class="py-2.5 text-muted-foreground">
            {{ detail.status === 'APPROVED' ? '공개 주소' : '확인용 주소' }}
          </dt>
          <dd class="py-2.5">
            <a
              :href="detail.status === 'APPROVED' ? detail.serviceUrl : detail.devServiceUrl"
              target="_blank"
              rel="noopener noreferrer"
              class="inline-flex items-center gap-1 text-primary hover:underline"
            >
              {{ detail.status === 'APPROVED' ? detail.serviceUrl : detail.devServiceUrl }}
              <ExternalLinkIcon class="size-3.5" aria-hidden="true" />
            </a>
          </dd>
        </dl>
      </SectionCard>

      <SectionCard title="승인자 의견">
        <p
          :class="
            cn(
              'whitespace-pre-line',
              (isPending || detail.status === 'CANCELED') && 'text-muted-foreground',
            )
          "
        >
          {{ reviewerOpinion }}
        </p>
      </SectionCard>
    </div>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="요청을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="text-muted-foreground">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="공개 요청 현황" :breadcrumbs="breadcrumbs" />
    <p role="alert" class="text-danger">{{ loadError }}</p>
  </template>

  <LoadingRegion v-else label="공개 요청을 불러오는 중">
    <SkeletonPageHeader action />
    <SkeletonCard :header="false" :lines="0">
      <div class="grid grid-cols-3 gap-4">
        <div v-for="step in 3" :key="step" class="flex flex-col items-center gap-2">
          <Skeleton class="size-8 rounded-full" />
          <Skeleton class="h-4 w-16" />
        </div>
      </div>
    </SkeletonCard>
    <div class="grid items-start gap-4 lg:grid-cols-2">
      <SkeletonCard :lines="3" />
      <SkeletonCard :lines="3" />
    </div>
  </LoadingRegion>
</template>
