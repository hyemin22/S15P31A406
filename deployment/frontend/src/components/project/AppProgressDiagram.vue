<script lang="ts">
import type { ProjectDetail } from '@/api/project'
import type { LatestDevDeployment } from '@/api/deployment'
import { formatDateTime } from '@/lib/format'
import { stageOfStatus } from '@/components/project/AppStageBadge.vue'
import { REVIEW_LABELS, type ReviewComment } from '@/components/project/ReviewCommentDialog.vue'

/**
 * 완료 · 지금 단계 · 진행 중(확인용 배포의 빌드 · 반영) · 아직 안 온 단계,
 * 막힌 단계(확인용 배포 실패, 심사의 보완 요청 · 지난 기록의 반려), 취소된 확인용 배포, 비공개로 내려간 운영 단계
 */
export type ProgressState =
  | 'done'
  | 'current'
  | 'running'
  | 'todo'
  | 'failed'
  | 'canceled'
  | 'paused'

export interface ProgressStep {
  label: string
  state: ProgressState
  /** 단계 아래 한 줄 설명 */
  summary: string
  /** 「열기」 버튼으로 새 탭에 여는 주소(확인용 주소, 서비스 주소) */
  link: StepLink | null
  /** 덧붙이는 글(요청 일시) */
  notes: string[]
  /** 「확인」 버튼으로 창을 열어 보여 주는 승인자 의견. 의견이 없거나 볼 수 없으면 null입니다. */
  review: StepReview | null
  /**
   * 확인용 배포 칸의 최근 배포. 담당 현업자 · 관리자에게 빌드 중이면 「취소」, 실패면 「오류」(빌드 로그) 버튼을 둡니다.
   * 다른 칸이거나 볼 수 없으면 null입니다.
   */
  deployment: LatestDevDeployment | null
}

/** 진행 단계에서 여는 심사 의견과, 창 아래 「공개 요청 자세히 보기」로 가는 공개 요청 ID */
export interface StepReview extends ReviewComment {
  publishRequestId: number
}

export interface StepLink {
  /** 화면 읽기 프로그램에 읽어 주는 짧은 이름(화면에는 「열기」만 보입니다) */
  label: string
  href: string
}

/** http · https 주소만 버튼으로 엽니다. 값이 없거나 다른 형식이면 버튼을 두지 않습니다. */
function stepLink(label: string, href: string | null | undefined): StepLink | null {
  if (!href) return null
  try {
    return ['http:', 'https:'].includes(new URL(href).protocol) ? { label, href } : null
  } catch {
    return null
  }
}

/**
 * 앱 상세의 진행 단계(개발 › 확인용 배포 › 공개 심사 › 정식 운영). 단계 배지(stageOfStatus)와 같은 기준으로,
 * 중지 · 보관(비공개)되거나 폐기된 앱은 확인용 배포까지로 돌아가 공개 심사와 정식 운영을 다시 미완료로 둡니다.
 * [showPrivate]이면(담당 현업자 · 관리자) 확인용 주소와 승인자 의견을 함께 담습니다.
 */
export function progressSteps(project: ProjectDetail, showPrivate: boolean): ProgressStep[] {
  const stage = stageOfStatus(project.status, !!project.pendingPublishRequest)
  const hasRepo = !!project.repoUrl
  const devDeployed = !!project.developImageName
  const review = project.latestReview

  const develop: ProgressStep = {
    label: '개발',
    state: hasRepo ? 'done' : 'current',
    summary: hasRepo ? '저장소 연결됨' : '저장소 연결 전',
    link: null,
    notes: [],
    review: null,
    deployment: null,
  }
  const devDeploy: ProgressStep = {
    label: '확인용 배포',
    state: devDeployed ? 'done' : hasRepo ? 'current' : 'todo',
    summary: devDeployed ? '확인용 배포 완료' : '확인용 배포 전',
    link: devDeployed && showPrivate ? stepLink('확인용 주소', project.devServiceUrl) : null,
    notes: [],
    review: null,
    deployment: null,
  }
  // 최근 확인용 배포 상태(S15P31A406-290). 빌드 · 반영 중에도 이전 버전은 확인용 주소에 그대로 떠 있으므로 「열기」를 둡니다.
  // 실패하면 「열기」 자리에 빌드 로그를 여는 「오류」를 둡니다. 성공은 위 기본값(지금 떠 있는 버전 기준)을 따릅니다.
  // 취소하면 경고 아이콘으로 알리되(S15P31A406-326), 이전 버전은 그대로 떠 있으므로 「열기」는 위 기본값대로 둡니다.
  const latest = project.latestDevDeployment
  if (latest) {
    if (showPrivate) devDeploy.deployment = latest
    switch (latest.status) {
      case 'BUILDING':
        devDeploy.state = 'running'
        devDeploy.summary = '빌드 중'
        break
      case 'DEPLOYING':
        devDeploy.state = 'running'
        devDeploy.summary = '확인용 주소에 반영 중'
        break
      case 'FAILED':
        devDeploy.state = 'failed'
        devDeploy.summary = '확인용 배포 실패'
        devDeploy.link = null
        break
      case 'CANCELED':
        devDeploy.state = 'canceled'
        devDeploy.summary = '확인용 배포 취소됨'
        break
    }
  }
  /** 새 확인용 배포가 진행 중이거나 실패했으면 그 칸이 지금 할 일입니다. */
  const devDeployActive = devDeploy.state === 'running' || devDeploy.state === 'failed'
  const operate: ProgressStep = {
    label: '정식 운영',
    state: 'todo',
    summary: '공개 전',
    link: null,
    notes: [],
    review: null,
    deployment: null,
  }

  if (stage === 'STOPPED') {
    // 비공개 · 폐기: 진행도가 확인용 배포 뒤로 밀립니다. 확인용 배포를 한 적이 없어도 그 단계로 봅니다.
    if (hasRepo && !devDeployActive && devDeploy.state !== 'canceled') devDeploy.state = devDeployed ? 'done' : 'current'
    return [
      develop,
      devDeploy,
      {
        label: '공개 심사',
        state: 'todo',
        summary: '공개 전',
        link: null,
        notes: [],
        review: null,
        deployment: null,
      },
      {
        ...operate,
        state: 'paused',
        summary: project.status === 'DISPOSED' ? '폐기됨' : '비공개됨',
      },
    ]
  }

  const reviewStep: ProgressStep = {
    label: '공개 심사',
    state: 'todo',
    summary: '공개 요청 전',
    link: null,
    notes: [],
    review: null,
    deployment: null,
  }
  const pending = project.pendingPublishRequest
  if (pending) {
    reviewStep.state = 'current'
    reviewStep.summary = project.status === 'OPERATING' ? '업데이트 심사 중' : '심사 중'
    reviewStep.notes = [`${formatDateTime(pending.requestedAt)} 요청`]
  } else if (review) {
    const result = REVIEW_LABELS[review.status]
    const decidedAt = review.closedAt ? formatDateTime(review.closedAt) : null
    reviewStep.summary = `${project.status === 'OPERATING' ? '최근 심사: ' : ''}${result}${decidedAt ? ` · ${decidedAt}` : ''}`
    if (showPrivate && review.reviewerComment) {
      reviewStep.review = {
        result,
        decidedAt,
        comment: review.reviewerComment,
        publishRequestId: review.publishRequestId,
      }
    }
    // 운영 중인 앱은 업데이트가 반려돼도 이미 공개 심사를 지났습니다.
    reviewStep.state =
      project.status === 'OPERATING' || review.status === 'APPROVED' ? 'done' : 'failed'
  } else if (project.status === 'OPERATING') {
    reviewStep.state = 'done'
    reviewStep.summary = '승인'
  } else if (devDeployed && !devDeployActive) {
    reviewStep.state = 'current'
  }

  if (project.status === 'OPERATING') {
    operate.state = 'done'
    operate.summary = pending ? '운영 중 · 새 버전 심사 중' : '운영 중'
    operate.link = stepLink('서비스 주소', project.serviceUrl)
  }
  return [develop, devDeploy, reviewStep, operate]
}

/**
 * 최근 심사에서 보완 요청을 받아 개발 단계로 되돌아갔는지. 반려 · 승인, 새 심사 중이거나 비공개 · 폐기된 앱은 아닙니다.
 * 진행 단계 위쪽에 공개 심사에서 개발로 돌아가는 화살표를 그립니다.
 */
export function sentBackToDevelop(project: ProjectDetail): boolean {
  const stage = stageOfStatus(project.status, !!project.pendingPublishRequest)
  return (
    stage !== 'STOPPED' &&
    !project.pendingPublishRequest &&
    project.latestReview?.status === 'CHANGE_REQUIRED'
  )
}
</script>

<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  CheckIcon,
  CircleStopIcon,
  ExternalLinkIcon,
  EyeOffIcon,
  LoaderCircleIcon,
  MessageSquareTextIcon,
  TriangleAlertIcon,
  Undo2Icon,
  XIcon,
} from '@lucide/vue'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import SectionCard from '@/components/common/SectionCard.vue'
import ReviewCommentDialog from '@/components/project/ReviewCommentDialog.vue'
import BuildLogDialog from '@/components/project/BuildLogDialog.vue'
import DevDeployCancelDialog from '@/components/project/DevDeployCancelDialog.vue'

const props = defineProps<{
  project: ProjectDetail
  /**
   * 담당 현업자 · 관리자에게만 확인용 주소와 승인자 의견, 확인용 배포의 취소 · 빌드 로그 버튼을 보여 줍니다.
   * 취소(DEP-16)와 빌드 로그(DEP-10)도 담당 현업자와 관리자만 할 수 있습니다.
   */
  showPrivate: boolean
}>()

const emit = defineEmits<{
  /** 확인용 배포를 취소했거나 상태가 바뀌었으니 앱을 다시 불러옵니다. */
  changed: []
}>()

const cancelOpen = ref(false)

const steps = computed(() => progressSteps(props.project, props.showPrivate))
const disposed = computed(() => props.project.status === 'DISPOSED')
const sentBack = computed(() => sentBackToDevelop(props.project))

/**
 * 보조 기술이 읽을 지금 단계. 진행 중인 단계가 없으면(운영 중 · 비공개) 마지막으로 마친 단계입니다.
 * 확인용 배포를 취소해도 이전 버전이 떠 있으면 공개 심사가 지금 단계이므로, 취소된 칸은 다른 지금 단계가 없을 때만 고릅니다.
 */
const currentIndex = computed(() => {
  const states = steps.value.map((step) => step.state)
  const active = states.findIndex(
    (state) => state === 'current' || state === 'running' || state === 'failed',
  )
  if (active >= 0) return active
  const canceled = states.indexOf('canceled')
  if (canceled >= 0) return canceled
  return states.lastIndexOf('done')
})

const STEP_CIRCLE: Record<ProgressState, string> = {
  done: 'bg-primary text-primary-foreground',
  current: 'border-2 border-primary bg-card text-primary',
  running: 'border-2 border-primary bg-card text-primary',
  todo: 'border bg-card text-muted-foreground',
  failed: 'bg-danger-soft text-danger-soft-foreground',
  canceled: 'bg-warning-soft text-warning-soft-foreground',
  paused: 'border border-dashed bg-muted text-muted-foreground',
}

const STEP_LABEL: Record<ProgressState, string> = {
  done: '',
  current: 'text-primary',
  running: 'text-primary',
  todo: 'text-muted-foreground',
  failed: 'text-danger',
  canceled: 'text-warning-soft-foreground',
  paused: 'text-muted-foreground',
}

/**
 * 단계 사이 선은 앞 단계까지 마쳤으면 채웁니다. 취소된 확인용 배포도 이전 버전이 떠 있어
 * 다음 단계로 넘어갔으면(공개 심사가 지금 단계 · 완료) 마친 것으로 봅니다.
 */
function lineDone(index: number) {
  const previous = steps.value[index - 1]?.state
  const state = steps.value[index]?.state
  if (state === 'paused') return false
  return previous === 'done' || (previous === 'canceled' && state !== 'todo')
}
</script>

<template>
  <SectionCard title="진행 단계" class="@container">
    <div class="relative">
      <!--
        보완 요청: 넓으면 단계 줄 위쪽에 공개 심사(3번째 칸 가운데, 62.5%)에서 개발(1번째 칸 가운데, 12.5%)로
        돌아가는 화살표를 그립니다. 좁은 세로 배치에서는 화살표가 설명 글과 버튼을 가로지르므로 공개 심사 칸에 글로 대신합니다.
      -->
      <div
        v-if="sentBack"
        data-testid="sent-back-arrow"
        class="relative hidden h-9 text-danger @xl:block"
        aria-hidden="true"
      >
        <span
          class="absolute top-3 right-[37.5%] bottom-1.5 left-[12.5%] -mx-px rounded-t-lg border-x-2 border-t-2 border-dashed border-current"
        />
        <svg
          viewBox="0 0 10 6"
          class="absolute bottom-0 left-[12.5%] h-1.5 w-2.5 -translate-x-1/2 fill-current"
        >
          <path d="M0 0h10L5 6z" />
        </svg>
        <span
          class="absolute top-3 left-[37.5%] -translate-x-1/2 -translate-y-1/2 bg-card px-1.5 text-caption font-medium"
        >
          보완 후 다시 요청
        </span>
      </div>
      <ol
        :class="
          cn(
            'grid gap-4 @xl:grid-cols-4 @xl:gap-0',
            disposed && 'pointer-events-none opacity-40 grayscale select-none',
          )
        "
        aria-label="앱 진행 단계"
        :aria-hidden="disposed ? 'true' : undefined"
      >
        <li
          v-for="(step, index) in steps"
          :key="step.label"
          :data-state="step.state"
          :aria-current="index === currentIndex ? 'step' : undefined"
          class="relative flex gap-3 @xl:flex-col @xl:items-center @xl:gap-1 @xl:px-2 @xl:text-center"
        >
          <!-- 넓으면 가로선으로 앞 단계와 잇고, 좁으면 세로선으로 다음 단계와 잇습니다. -->
          <span
            v-if="index > 0"
            :class="
              cn(
                'absolute top-[17px] right-1/2 -left-1/2 hidden h-0.5 @xl:block',
                lineDone(index) ? 'bg-primary' : 'bg-border',
              )
            "
            aria-hidden="true"
          />
          <span
            v-if="index < steps.length - 1"
            :class="
              cn(
                'absolute top-9 -bottom-4 left-[17px] w-0.5 @xl:hidden',
                lineDone(index + 1) ? 'bg-primary' : 'bg-border',
              )
            "
            aria-hidden="true"
          />
          <span
            :class="
              cn(
                'relative z-10 grid size-9 shrink-0 place-items-center rounded-full text-caption font-medium',
                STEP_CIRCLE[step.state],
              )
            "
            aria-hidden="true"
          >
            <CheckIcon v-if="step.state === 'done'" class="size-4" />
            <XIcon v-else-if="step.state === 'failed'" class="size-4" />
            <TriangleAlertIcon v-else-if="step.state === 'canceled'" class="size-4" />
            <LoaderCircleIcon v-else-if="step.state === 'running'" class="size-4 animate-spin" />
            <EyeOffIcon v-else-if="step.state === 'paused'" class="size-4" />
            <template v-else>{{ index + 1 }}</template>
          </span>
          <div class="flex min-w-0 flex-col gap-0.5 pb-1 @xl:mt-1 @xl:items-center">
            <span :class="cn('font-bold', STEP_LABEL[step.state])">{{ step.label }}</span>
            <span
              :role="step.deployment ? 'status' : undefined"
              class="text-caption text-muted-foreground"
              >{{ step.summary }}</span
            >
            <!-- 주소 전체를 쓰면 좁은 칸에서 여러 줄로 꺾이므로 작은 「열기」 버튼만 둡니다. -->
            <Button
              v-if="step.link"
              as-child
              variant="outline"
              size="xs"
              class="mt-0.5 self-start @xl:self-center"
            >
              <a :href="step.link.href" target="_blank" rel="noopener noreferrer">
                열기<ExternalLinkIcon aria-hidden="true" />
                <span class="sr-only">{{ step.link.label }} (새 탭에서 열림)</span>
              </a>
            </Button>
            <!-- 실패한 확인용 배포는 「열기」 자리에 빌드 로그를 여는 「오류」를 둡니다. -->
            <BuildLogDialog
              v-if="step.deployment?.status === 'FAILED'"
              :deployment-id="step.deployment.deploymentId"
            >
              <template #trigger>
                <Button
                  variant="outline"
                  size="xs"
                  class="mt-0.5 self-start text-danger @xl:self-center"
                >
                  오류<TriangleAlertIcon aria-hidden="true" />
                  <span class="sr-only">빌드 로그 보기</span>
                </Button>
              </template>
            </BuildLogDialog>
            <template v-if="step.deployment?.status === 'BUILDING'">
              <Button
                variant="outline"
                size="xs"
                class="mt-0.5 self-start @xl:self-center"
                @click="cancelOpen = true"
              >
                취소<CircleStopIcon aria-hidden="true" />
                <span class="sr-only">확인용 배포 취소</span>
              </Button>
              <DevDeployCancelDialog
                v-model:open="cancelOpen"
                :deployment-id="step.deployment.deploymentId"
                @changed="emit('changed')"
              />
            </template>
            <span
              v-for="note in step.notes"
              :key="note"
              class="text-caption break-all whitespace-pre-line text-muted-foreground"
            >
              {{ note }}
            </span>
            <template v-if="sentBack && step.label === '공개 심사'">
              <span
                class="inline-flex items-center gap-1 text-caption font-medium text-danger @xl:hidden"
                aria-hidden="true"
              >
                <Undo2Icon class="size-3" />개발로 돌아감
              </span>
              <span class="sr-only">보완 요청으로 개발 단계로 돌아갔습니다.</span>
            </template>
            <!-- 의견 전문은 칸을 길게 늘리므로 「확인」 버튼으로 창을 열어 보여 줍니다. -->
            <ReviewCommentDialog
              v-if="step.review"
              :review="step.review"
              :publish-request-id="step.review.publishRequestId"
            >
              <template #trigger>
                <Button variant="outline" size="xs" class="mt-0.5 self-start @xl:self-center">
                  확인<MessageSquareTextIcon aria-hidden="true" />
                  <span class="sr-only">심사 의견</span>
                </Button>
              </template>
            </ReviewCommentDialog>
          </div>
        </li>
      </ol>
      <div v-if="disposed" class="absolute inset-0 grid place-items-center">
        <span
          role="status"
          class="rounded-full border bg-card px-4 py-1.5 font-bold text-muted-foreground"
        >
          폐기됨
        </span>
      </div>
    </div>
  </SectionCard>
</template>
