<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { PublishRequestDetail } from '@/api/publishRequest'
import { cancelPublishRequest, getPublishRequest, imageVersion } from '@/api/publishRequest'
import { accessScopeLines } from '@/api/accessScope'
import { promotionFailureLabel } from '@/api/approval'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import PublishSecurityScanCard from '@/components/project/PublishSecurityScanCard.vue'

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
/** 요청자·앱 담당자·승인자·관리자가 아니면 상세를 볼 수 없습니다(DEP-14 403, S15P31A406-516). */
const forbidden = ref(false)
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
      case 'PROMOTING':
        return { label: '배포 승인', detail: `${reviewer} · 공개 전환 중`, state: 'current' }
      case 'PROMOTION_FAILED':
        return {
          label: promotionFailureLabel(request.promotionStep),
          detail: `${reviewer} · ${closedAt}`,
          state: 'stopped',
        }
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
    } else if (error instanceof ApiError && error.status === 403) {
      forbidden.value = true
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

onMounted(load)
</script>

<template>
  <div class="request-status">
    <template v-if="detail">
      <PageHeader title="공개 요청 현황" :breadcrumbs="breadcrumbs">
        <template #description>
          <p class="x-fc--secondary hp-fs--sm">
            {{ detail.projectName }} · 버전 {{ imageVersion(detail.imageName) }} ·
            {{ formatDateTime(detail.requestedAt) }}
          </p>
        </template>
        <template #actions>
          <div class="request-status__actions">
            <ApprovalStatusBadge :status="detail.status" />
            <template v-if="isPending && !confirming">
              <x-button text="요청 취소" @click="confirming = true" />
            </template>
            <template v-else-if="isPending">
              <span class="hp-fs--sm">요청을 취소할까요?</span>
              <x-button
                shape="solid"
                color="error"
                text="취소하기"
                :disabled="canceling"
                @click="cancel"
              />
              <x-button text="돌아가기" :disabled="canceling" @click="confirming = false" />
            </template>
          </div>
        </template>
      </PageHeader>

      <p v-if="statusMessage" role="status" class="x-fc--secondary hp-fs--sm">
        {{ statusMessage }}
      </p>
      <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">{{ errorMessage }}</p>

      <x-page-contents>
        <ol class="request-status__steps" aria-label="진행 단계">
          <li
            v-for="(step, index) in steps"
            :key="index"
            class="request-status__step"
            :aria-current="step.state === 'current' ? 'step' : undefined"
          >
            <div class="request-status__track">
              <span
                v-if="index > 0"
                class="request-status__line"
                :class="{ 'request-status__line--done': step.state !== 'todo' }"
                aria-hidden="true"
              />
              <span
                class="request-status__mark hp-fs--sm hp-fw--medium"
                :class="`request-status__mark--${step.state}`"
                aria-hidden="true"
              >
                <x-icon v-if="step.state === 'done'" icon="check" />
                <x-icon v-else-if="step.state === 'stopped'" icon="x-close" />
                <template v-else>{{ index + 1 }}</template>
              </span>
            </div>
            <span class="request-status__label" :class="`request-status__label--${step.state}`">
              {{ step.label }}
            </span>
            <span v-if="step.detail" class="x-fc--secondary hp-fs--sm">
              {{ step.detail }}
            </span>
          </li>
        </ol>
      </x-page-contents>

      <div class="request-status__columns">
        <x-page-contents>
          <x-box title="제출 내용">
            <NoticeBox
              v-if="detail.sameVersion"
              title="코드는 공개된 버전과 같습니다"
              data-testid="same-version-notice"
            >
              <p class="hp-fs--sm">
                공개 범위 · 사용 데이터만 바뀌어 심사합니다. 중지된 앱은 승인되면 이 버전으로 다시
                운영됩니다.
              </p>
            </NoticeBox>
            <dl class="request-status__info">
              <dt>변경 내역</dt>
              <dd class="hp-pre">{{ detail.changeLog }}</dd>
              <dt>사용 데이터</dt>
              <dd>
                <span v-if="detail.dataSources.length === 0">없음</span>
                <ul v-else class="request-status__sources" aria-label="요청한 데이터 소스">
                  <li v-for="source in detail.dataSources" :key="source.dataSourceId">
                    <DataSourceSummary :data-source="source" :is-new="source.isNew" />
                  </li>
                </ul>
              </dd>
              <dt>공개 범위</dt>
              <dd data-testid="access-scope">
                <p v-for="line in accessScopeLines(detail.accessScope)" :key="line">{{ line }}</p>
              </dd>
              <dt>{{ detail.status === 'APPROVED' ? '공개 주소' : '확인용 주소' }}</dt>
              <dd>
                <a
                  :href="detail.status === 'APPROVED' ? detail.serviceUrl : detail.devServiceUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="request-status__link"
                >
                  {{ detail.status === 'APPROVED' ? detail.serviceUrl : detail.devServiceUrl }}
                  <x-icon icon="link-external-01" size="xs" />
                </a>
              </dd>
            </dl>
          </x-box>
        </x-page-contents>

        <PublishSecurityScanCard :publish-request-id="detail.publishRequestId" />

        <x-page-contents v-if="detail.ragResult?.status === 'FAIL'" data-testid="rag-fail">
          <x-box title="거버넌스 보안 검사">
            <NoticeBox tone="warning" title="승인자가 함께 볼 항목이 있습니다">
              <p class="hp-fs--sm">
                공개 요청은 접수되었습니다. 기획서(PLAN.md)를 회사 보안 문서에 비춰 검사했더니
                확인이 필요한 기능이 있어, 승인자가 아래 내용을 함께 보고 승인하거나 보완
                요청합니다. 법률 검토나 동의서가 필요하면 보완 요청으로 안내받습니다.
              </p>
            </NoticeBox>
            <ul class="request-status__rag" aria-label="승인자가 함께 볼 기능">
              <li v-for="feature in detail.ragResult.failedFeatures" :key="feature.name">
                <p class="hp-fw--medium">{{ feature.name }}</p>
                <p class="hp-pre hp-fs--sm">{{ feature.description }}</p>
                <p v-if="feature.suggestion" class="hp-pre hp-fs--sm x-fc--secondary">
                  수정 제안: {{ feature.suggestion }}
                </p>
              </li>
            </ul>
          </x-box>
        </x-page-contents>

        <x-page-contents v-if="detail.status === 'PROMOTION_FAILED'">
          <x-box :title="promotionFailureLabel(detail.promotionStep)">
            <p class="x-fc--secondary hp-fs--sm">
              공개 중인 버전과 공개 DB, 확인용 배포는 그대로입니다. 아래 사유를 보고 고친 뒤 확인용
              배포부터 다시 해 공개 요청을 새로 올려 주세요.
            </p>
            <p v-if="detail.promotionError" class="hp-pre request-status__promotion-error">
              {{ detail.promotionError }}
            </p>
          </x-box>
        </x-page-contents>

        <x-page-contents>
          <x-box title="승인자 의견">
            <p
              class="hp-pre"
              :class="{ 'x-fc--secondary': isPending || detail.status === 'CANCELED' }"
            >
              {{ reviewerOpinion }}
            </p>
          </x-box>
        </x-page-contents>
      </div>
    </template>

    <template v-else-if="notFound">
      <PageHeader title="요청을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">삭제되었거나 잘못된 주소입니다.</p>
    </template>

    <template v-else-if="forbidden">
      <PageHeader title="이 공개 요청을 볼 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">요청한 사람, 앱 담당자, 승인자, 관리자만 볼 수 있습니다.</p>
    </template>

    <template v-else-if="loadError">
      <PageHeader title="공개 요청 현황" :breadcrumbs="breadcrumbs" />
      <p role="alert" class="x-fc--error">{{ loadError }}</p>
    </template>

    <LoadingRegion v-else label="공개 요청을 불러오는 중">
      <SkeletonPageHeader action />
      <SkeletonCard :header="false" :lines="0">
        <div class="request-status__skeleton-steps">
          <div v-for="step in 3" :key="step" class="request-status__skeleton-step">
            <x-skeleton shape="circle" width="32px" height="32px" />
            <x-skeleton width="64px" height="16px" />
          </div>
        </div>
      </SkeletonCard>
      <div class="request-status__columns">
        <SkeletonCard :lines="3" />
        <SkeletonCard :lines="3" />
      </div>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.request-status {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.request-status__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: var(--x-spacing-sm);
}
.request-status__steps,
.request-status__skeleton-steps {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
}
.request-status__step,
.request-status__skeleton-step {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--x-spacing-xs);
  text-align: center;
}
.request-status__track {
  position: relative;
  display: flex;
  justify-content: center;
  width: 100%;
}
.request-status__line {
  position: absolute;
  top: 50%;
  right: 50%;
  left: -50%;
  height: var(--x-border-width-lg);
  background: var(--x-color-border-divider);
  transform: translateY(-50%);
}
.request-status__line--done {
  background: var(--x-color-fg-success);
}
.request-status__mark {
  position: relative;
  z-index: 1;
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-neutral);
}
.request-status__mark--done {
  border-color: var(--x-color-border-success);
  background: var(--x-color-fg-success);
  color: var(--x-color-fg-primary-invert);
}
.request-status__mark--current {
  border: var(--x-border-width-lg) solid var(--x-color-border-primary);
  color: var(--x-color-fg-primary);
}
/* 보완 요청 · 반려 · 요청 취소는 실패가 아니라 멈춘 단계라 중립 색입니다. */
.request-status__mark--stopped {
  background: var(--x-color-bg-disabled);
  color: var(--x-color-fg-secondary);
}
.request-status__label {
  margin-top: var(--x-spacing-xs);
  font-weight: 600;
}
.request-status__label--current {
  color: var(--x-color-fg-primary);
}
.request-status__columns {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-lg);
}
.request-status__info {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
}
.request-status__info dt,
.request-status__info dd {
  padding: var(--x-spacing-sm) 0;
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
}
.request-status__info dt:last-of-type,
.request-status__info dd:last-of-type {
  border-bottom: 0;
}
.request-status__info dt {
  color: var(--x-color-fg-secondary);
}
.request-status__sources {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.request-status__rag {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  margin-top: var(--x-spacing-md);
}
.request-status__rag li {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.request-status__link {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-primary);
}
.request-status__link:hover {
  text-decoration: underline;
}

@media (min-width: 1024px) {
  .request-status__columns {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.request-status__promotion-error {
  max-height: 320px;
  overflow: auto;
  font-family: monospace;
  font-size: 12px;
}
</style>
