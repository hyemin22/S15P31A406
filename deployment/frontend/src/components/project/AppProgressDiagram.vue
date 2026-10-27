<script lang="ts">
import type { ProjectDetail } from '@/api/project'
import { formatDateTime } from '@/lib/format'
import { stageOfStatus } from '@/components/project/AppStageBadge.vue'

/** 완료 · 지금 단계 · 아직 안 온 단계, 심사에서 막힌 단계(보완 요청 · 반려), 비공개로 내려간 운영 단계 */
export type ProgressState = 'done' | 'current' | 'todo' | 'failed' | 'paused'

export interface ProgressStep {
  label: string
  state: ProgressState
  /** 단계 아래 한 줄 설명 */
  summary: string
  /** 「열기」 버튼으로 새 탭에 여는 주소(확인용 주소, 서비스 주소) */
  link: StepLink | null
  /** 덧붙이는 글(요청 일시, 승인자 의견) */
  notes: string[]
}

export interface StepLink {
  /** 버튼 앞에 붙는 짧은 이름 */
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

const REVIEW_LABELS = { APPROVED: '승인', CHANGE_REQUIRED: '보완 요청', REJECTED: '반려' } as const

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
  const reviewNotes =
    review && showPrivate && review.reviewerComment ? [`의견: ${review.reviewerComment}`] : []

  const develop: ProgressStep = {
    label: '개발',
    state: hasRepo ? 'done' : 'current',
    summary: hasRepo ? '저장소 연결됨' : '저장소 연결 전',
    link: null,
    notes: [],
  }
  const devDeploy: ProgressStep = {
    label: '확인용 배포',
    state: devDeployed ? 'done' : hasRepo ? 'current' : 'todo',
    summary: devDeployed ? '확인용 배포 완료' : '확인용 배포 전',
    link: devDeployed && showPrivate ? stepLink('확인용 주소', project.devServiceUrl) : null,
    notes: [],
  }
  const operate: ProgressStep = {
    label: '정식 운영',
    state: 'todo',
    summary: '공개 전',
    link: null,
    notes: [],
  }

  if (stage === 'STOPPED') {
    // 비공개 · 폐기: 진행도가 확인용 배포 뒤로 밀립니다. 확인용 배포를 한 적이 없어도 그 단계로 봅니다.
    if (hasRepo) devDeploy.state = devDeployed ? 'done' : 'current'
    return [
      develop,
      devDeploy,
      { label: '공개 심사', state: 'todo', summary: '공개 전', link: null, notes: [] },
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
  }
  const pending = project.pendingPublishRequest
  if (pending) {
    reviewStep.state = 'current'
    reviewStep.summary = project.status === 'OPERATING' ? '업데이트 심사 중' : '심사 중'
    reviewStep.notes = [`${formatDateTime(pending.requestedAt)} 요청`]
  } else if (review) {
    const decidedAt = review.closedAt ? ` · ${formatDateTime(review.closedAt)}` : ''
    reviewStep.summary = `${project.status === 'OPERATING' ? '최근 심사: ' : ''}${REVIEW_LABELS[review.status]}${decidedAt}`
    reviewStep.notes = reviewNotes
    // 운영 중인 앱은 업데이트가 반려돼도 이미 공개 심사를 지났습니다.
    reviewStep.state =
      project.status === 'OPERATING' || review.status === 'APPROVED' ? 'done' : 'failed'
  } else if (project.status === 'OPERATING') {
    reviewStep.state = 'done'
    reviewStep.summary = '승인'
  } else if (devDeployed) {
    reviewStep.state = 'current'
  }

  if (project.status === 'OPERATING') {
    operate.state = 'done'
    operate.summary = pending ? '운영 중 · 새 버전 심사 중' : '운영 중'
    operate.link = stepLink('서비스 주소', project.serviceUrl)
  }
  return [develop, devDeploy, reviewStep, operate]
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { CheckIcon, ExternalLinkIcon, EyeOffIcon, XIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import SectionCard from '@/components/common/SectionCard.vue'

const props = defineProps<{
  project: ProjectDetail
  /** 담당 현업자 · 관리자에게만 확인용 주소와 승인자 의견을 보여 줍니다. */
  showPrivate: boolean
}>()

const steps = computed(() => progressSteps(props.project, props.showPrivate))
const disposed = computed(() => props.project.status === 'DISPOSED')

/** 보조 기술이 읽을 지금 단계. 진행 중인 단계가 없으면(운영 중 · 비공개) 마지막으로 마친 단계입니다. */
const currentIndex = computed(() => {
  const active = steps.value.findIndex(
    (step) => step.state === 'current' || step.state === 'failed',
  )
  if (active >= 0) return active
  return steps.value.map((step) => step.state).lastIndexOf('done')
})

const STEP_CIRCLE: Record<ProgressState, string> = {
  done: 'bg-primary text-primary-foreground',
  current: 'border-2 border-primary bg-card text-primary',
  todo: 'border bg-card text-muted-foreground',
  failed: 'bg-danger-soft text-danger-soft-foreground',
  paused: 'border border-dashed bg-muted text-muted-foreground',
}

const STEP_LABEL: Record<ProgressState, string> = {
  done: '',
  current: 'text-primary',
  todo: 'text-muted-foreground',
  failed: 'text-danger',
  paused: 'text-muted-foreground',
}

/** 단계 사이 선은 앞 단계까지 마쳤으면 채웁니다. */
function lineDone(index: number) {
  return steps.value[index - 1]?.state === 'done' && steps.value[index]?.state !== 'paused'
}
</script>

<template>
  <SectionCard title="진행 단계" class="@container">
    <div class="relative">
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
            <EyeOffIcon v-else-if="step.state === 'paused'" class="size-4" />
            <template v-else>{{ index + 1 }}</template>
          </span>
          <div class="flex min-w-0 flex-col gap-0.5 pb-1 @xl:mt-1 @xl:items-center">
            <span :class="cn('font-bold', STEP_LABEL[step.state])">{{ step.label }}</span>
            <span class="text-caption text-muted-foreground">{{ step.summary }}</span>
            <!-- 주소 전체를 쓰면 좁은 칸에서 여러 줄로 꺾이므로 작은 「열기」 버튼만 둡니다. -->
            <span v-if="step.link" class="mt-0.5 flex items-center gap-2 text-caption">
              <span class="text-muted-foreground">{{ step.link.label }}</span>
              <Button as-child variant="outline" size="xs">
                <a :href="step.link.href" target="_blank" rel="noopener noreferrer">
                  열기<ExternalLinkIcon aria-hidden="true" />
                  <span class="sr-only">{{ step.link.label }} (새 탭에서 열림)</span>
                </a>
              </Button>
            </span>
            <span
              v-for="note in step.notes"
              :key="note"
              class="text-caption break-all whitespace-pre-line text-muted-foreground"
            >
              {{ note }}
            </span>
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
