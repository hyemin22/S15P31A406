<script lang="ts">
import type { ProjectDetail } from '@/api/project'
import type { LatestDevDeployment } from '@/api/deployment'
import { formatDateTime } from '@/lib/format'
import { stageOfStatus } from '@/components/project/AppStageBadge.vue'
import { REVIEW_LABELS, type ReviewComment } from '@/components/project/ReviewCommentDialog.vue'
import { isAppDatabaseStep, promotionFailureLabel } from '@/api/approval'

/**
 * 완료 · 지금 단계 · 진행 중(확인용 배포의 빌드 · 반영) · 아직 안 온 단계,
 * 막힌 단계(확인용 배포 실패, 심사의 보완 요청 · 지난 기록의 반려), 취소된 확인용 배포, 비공개로 내려간 운영 단계
 */
export type ProgressState =
  'done' | 'current' | 'running' | 'todo' | 'failed' | 'canceled' | 'paused'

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
    if (hasRepo && !devDeployActive && devDeploy.state !== 'canceled')
      devDeploy.state = devDeployed ? 'done' : 'current'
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
  } else if (review?.status === 'PROMOTING') {
    // 승인 뒤 데이터 권한을 받은 새 버전이 뜨고 공개 주소를 바꿀 때까지 전환 중입니다(S15P31A406-564). 앱 DB를 쓰는 앱은 공개 DB도 복제 · 마이그레이션합니다(ADR 0035).
    reviewStep.state = 'running'
    reviewStep.summary = REVIEW_LABELS.PROMOTING
    reviewStep.notes = [
      isAppDatabaseStep(review.promotionStep)
        ? '공개 DB를 복제 · 마이그레이션하는 중입니다.'
        : '데이터 권한을 받은 새 버전을 띄우는 중입니다. 다 뜨면 공개 주소를 바꿉니다.',
    ]
  } else if (review) {
    const result =
      review.status === 'PROMOTION_FAILED'
        ? promotionFailureLabel(review.promotionStep)
        : REVIEW_LABELS[review.status]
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
    // 승인 뒤 공개 전환이 실패하면 공개 중인 버전과 확인용 배포는 그대로이고, 고친 뒤 공개 요청을 새로 올립니다.
    if (review.status === 'PROMOTION_FAILED') {
      reviewStep.notes = [
        '공개 중인 버전과 확인용 배포는 그대로입니다. 실패 사유는 공개 요청 현황에서 보고, 고친 뒤 공개 요청을 새로 올려 주세요.',
      ]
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
import ReviewCommentDialog from '@/components/project/ReviewCommentDialog.vue'
import BuildLogDialog from '@/components/project/BuildLogDialog.vue'
import DevDeployCancelDialog from '@/components/project/DevDeployCancelDialog.vue'
import DevSecurityScanDialog from '@/components/project/DevSecurityScanDialog.vue'
import type { DevDeployStatus } from '@/api/deployment'

/** 빌드가 끝나 보안 검사 결과를 볼 수 있는 확인용 배포 상태입니다. 실패한 빌드는 검사 전에 멈췄으면 그렇다고 알려 줍니다. */
const SCANNED_DEPLOY_STATUSES: DevDeployStatus[] = ['DEPLOYING', 'SUCCEEDED', 'FAILED']

const props = defineProps<{
  project: ProjectDetail
  /**
   * 담당 현업자 · 관리자에게만 확인용 주소와 승인자 의견, 확인용 배포의 취소 · 빌드 로그 · 보안 검사 버튼을 보여 줍니다.
   * 취소(DEP-16), 빌드 로그(DEP-10), 보안 검사 결과(DEP-17)도 담당 현업자와 관리자만 할 수 있습니다.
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

/**
 * 단계 표시 안의 아이콘. 완료 체크, 실패 X, 취소 경고, 진행 중 도는 아이콘, 비공개 눈 가림이고,
 * 지금 단계와 아직 안 온 단계는 번호를 씁니다. 색은 화면 스타일의 progress__mark--{상태}가 정합니다.
 */
const STEP_ICON: Record<ProgressState, string | null> = {
  done: 'check',
  current: null,
  running: 'loading-01',
  todo: null,
  failed: 'x-close',
  canceled: 'alert-triangle',
  paused: 'eye-off',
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
  <x-page-contents>
    <x-box title="진행 단계">
      <div class="progress">
        <!--
          보완 요청: 넓으면 단계 줄 위쪽에 공개 심사(3번째 칸 가운데, 62.5%)에서 개발(1번째 칸 가운데, 12.5%)로
          돌아가는 화살표를 그립니다. 좁은 세로 배치에서는 화살표가 설명 글과 버튼을 가로지르므로 공개 심사 칸에 글로 대신합니다.
        -->
        <div
          v-if="sentBack"
          data-testid="sent-back-arrow"
          class="progress__sent-back x-fc--error"
          aria-hidden="true"
        >
          <span class="progress__sent-back-line" />
          <svg viewBox="0 0 10 6" class="progress__sent-back-head">
            <path d="M0 0h10L5 6z" />
          </svg>
          <span class="progress__sent-back-label hp-fs--sm hp-fw--medium">보완 후 다시 요청</span>
        </div>
        <ol
          class="progress__list"
          :class="{ 'progress__list--disposed': disposed }"
          aria-label="앱 진행 단계"
          :aria-hidden="disposed ? 'true' : undefined"
        >
          <li
            v-for="(step, index) in steps"
            :key="step.label"
            :data-state="step.state"
            :aria-current="index === currentIndex ? 'step' : undefined"
            class="progress__step"
          >
            <!-- 넓으면 가로선으로 앞 단계와 잇고, 좁으면 세로선으로 다음 단계와 잇습니다. -->
            <span
              v-if="index > 0"
              class="progress__line progress__line--across"
              :class="{ 'progress__line--done': lineDone(index) }"
              aria-hidden="true"
            />
            <span
              v-if="index < steps.length - 1"
              class="progress__line progress__line--down"
              :class="{ 'progress__line--done': lineDone(index + 1) }"
              aria-hidden="true"
            />
            <span
              class="progress__mark hp-fs--sm hp-fw--medium"
              :class="`progress__mark--${step.state}`"
              aria-hidden="true"
            >
              <x-icon v-if="STEP_ICON[step.state]" :icon="STEP_ICON[step.state]!" />
              <template v-else>{{ index + 1 }}</template>
            </span>
            <div class="progress__body">
              <span class="progress__label" :class="`progress__label--${step.state}`">
                {{ step.label }}
              </span>
              <span
                :role="step.deployment ? 'status' : undefined"
                class="x-fc--secondary hp-fs--sm"
              >
                {{ step.summary }}
              </span>
              <!-- 주소 전체를 쓰면 좁은 칸에서 여러 줄로 꺾이므로 작은 「열기」 버튼만 둡니다. -->
              <x-button
                v-if="step.link"
                class="progress__action"
                size="small"
                trailing-icon="link-external-01"
                :href="step.link.href"
                target="_blank"
              >
                열기<span class="sr-only">{{ step.link.label }} (새 탭에서 열림)</span>
              </x-button>
              <!-- 실패한 확인용 배포는 「열기」 자리에 빌드 로그를 여는 「오류」를 둡니다. -->
              <BuildLogDialog
                v-if="step.deployment?.status === 'FAILED'"
                :deployment-id="step.deployment.deploymentId"
              >
                <template #trigger>
                  <x-button
                    class="progress__action"
                    size="small"
                    color="error"
                    trailing-icon="alert-triangle"
                    aria-haspopup="dialog"
                  >
                    오류<span class="sr-only">빌드 로그 보기</span>
                  </x-button>
                </template>
              </BuildLogDialog>
              <!-- 빌드가 끝난 확인용 배포는 보안 검사(Trivy) 결과를 창으로 봅니다(DEP-17). -->
              <DevSecurityScanDialog
                v-if="step.deployment && SCANNED_DEPLOY_STATUSES.includes(step.deployment.status)"
                :deployment-id="step.deployment.deploymentId"
              >
                <template #trigger>
                  <x-button
                    class="progress__action"
                    size="small"
                    trailing-icon="shield-tick"
                    aria-haspopup="dialog"
                    data-testid="dev-security-scan-button"
                  >
                    보안 검사<span class="sr-only">결과 보기</span>
                  </x-button>
                </template>
              </DevSecurityScanDialog>
              <template v-if="step.deployment?.status === 'BUILDING'">
                <x-button
                  class="progress__action"
                  size="small"
                  trailing-icon="stop-circle"
                  @click="cancelOpen = true"
                >
                  취소<span class="sr-only">확인용 배포 취소</span>
                </x-button>
                <DevDeployCancelDialog
                  v-model:open="cancelOpen"
                  :deployment-id="step.deployment.deploymentId"
                  @changed="emit('changed')"
                />
              </template>
              <span
                v-for="note in step.notes"
                :key="note"
                class="progress__note x-fc--secondary hp-fs--sm"
              >
                {{ note }}
              </span>
              <template v-if="sentBack && step.label === '공개 심사'">
                <span
                  class="progress__returned x-fc--error hp-fs--sm hp-fw--medium"
                  aria-hidden="true"
                >
                  <x-icon icon="reverse-left" size="xs" />개발로 돌아감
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
                  <x-button
                    class="progress__action"
                    size="small"
                    trailing-icon="message-text-square-01"
                    aria-haspopup="dialog"
                  >
                    확인<span class="sr-only">심사 의견</span>
                  </x-button>
                </template>
              </ReviewCommentDialog>
            </div>
          </li>
        </ol>
        <div v-if="disposed" class="progress__disposed">
          <x-status-badge role="status" color="neutral">폐기됨</x-status-badge>
        </div>
      </div>
    </x-box>
  </x-page-contents>
</template>

<style scoped>
/* 카드 폭이 576px 이상이면 가로 4칸, 좁으면 세로 목록으로 그립니다. */
.progress {
  /* 단계 원 크기와 보완 요청 화살표 머리 크기. 선 위치는 이 값에서 계산합니다. */
  --progress-mark-size: 36px;
  --progress-arrow-height: 6px;
  position: relative;
  container-type: inline-size;
}
.progress__list {
  display: grid;
  gap: var(--x-spacing-lg);
}
.progress__list--disposed {
  filter: grayscale(1);
  opacity: 0.4;
  pointer-events: none;
  user-select: none;
}
.progress__step {
  position: relative;
  display: flex;
  gap: var(--x-spacing-md);
}
.progress__line {
  position: absolute;
  background: var(--x-color-border-divider);
}
.progress__line--done {
  background: var(--x-color-fg-success);
}
.progress__line--across {
  display: none;
  top: calc(var(--progress-mark-size) / 2 - var(--x-border-width-md));
  right: 50%;
  left: -50%;
  height: var(--x-border-width-lg);
}
.progress__line--down {
  top: var(--x-size-base-lg);
  bottom: calc(-1 * var(--x-spacing-lg));
  left: calc(var(--progress-mark-size) / 2 - var(--x-border-width-md));
  width: var(--x-border-width-lg);
}
.progress__mark {
  position: relative;
  z-index: 1;
  display: grid;
  flex-shrink: 0;
  place-items: center;
  width: var(--progress-mark-size);
  height: var(--progress-mark-size);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-neutral);
}
.progress__mark--done {
  border-color: var(--x-color-border-success);
  background: var(--x-color-fg-success);
  color: var(--x-color-fg-primary-invert);
}
.progress__mark--current,
.progress__mark--running {
  border: var(--x-border-width-lg) solid var(--x-color-border-primary);
  color: var(--x-color-fg-primary);
}
.progress__mark--failed {
  border-color: var(--x-color-border-error);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.progress__mark--canceled {
  border-color: var(--x-color-border-warning);
  background: var(--x-color-badge-warning-bg);
  color: var(--x-color-badge-warning-fg);
}
.progress__mark--paused {
  border-style: dashed;
  background: var(--x-color-bg-disabled);
  color: var(--x-color-fg-neutral);
}
.progress__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
  padding-bottom: var(--x-spacing-xs);
}
.progress__label {
  font-weight: 600;
}
.progress__label--current,
.progress__label--running {
  color: var(--x-color-fg-primary);
}
.progress__label--failed {
  color: var(--x-color-fg-error);
}
.progress__label--canceled {
  color: var(--x-color-badge-warning-fg);
}
.progress__label--todo,
.progress__label--paused {
  color: var(--x-color-fg-neutral);
}
.progress__action {
  align-self: flex-start;
  margin-top: var(--x-spacing-2xs);
}
.progress__note {
  overflow-wrap: anywhere;
  white-space: pre-line;
}
.progress__returned {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.progress__sent-back {
  position: relative;
  display: none;
  height: 36px;
}
.progress__sent-back-line {
  position: absolute;
  top: var(--x-spacing-md);
  right: 37.5%;
  bottom: var(--progress-arrow-height);
  left: 12.5%;
  border: var(--x-border-width-lg) dashed currentColor;
  border-bottom: 0;
  border-radius: var(--x-radius-lg) var(--x-radius-lg) 0 0;
}
.progress__sent-back-head {
  position: absolute;
  bottom: 0;
  left: 12.5%;
  width: 10px;
  height: var(--progress-arrow-height);
  fill: currentColor;
  transform: translateX(-50%);
}
.progress__sent-back-label {
  position: absolute;
  top: var(--x-spacing-md);
  left: 37.5%;
  padding: 0 var(--x-spacing-xs);
  background: var(--x-color-bg-base);
  transform: translate(-50%, -50%);
}
.progress__disposed {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
}

@container (min-width: 576px) {
  .progress__sent-back {
    display: block;
  }
  .progress__list {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 0;
  }
  .progress__step {
    flex-direction: column;
    align-items: center;
    gap: var(--x-spacing-xs);
    padding: 0 var(--x-spacing-sm);
    text-align: center;
  }
  .progress__line--across {
    display: block;
  }
  .progress__line--down,
  .progress__returned {
    display: none;
  }
  .progress__body {
    align-items: center;
    margin-top: var(--x-spacing-xs);
  }
  .progress__action {
    align-self: center;
  }
}
</style>
