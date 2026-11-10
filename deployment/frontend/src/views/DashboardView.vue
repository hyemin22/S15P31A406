<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { appViewRoute } from '@/lib/appFrame'
import { useStatusPolling } from '@/lib/useStatusPolling'
import { isDevDeployInProgress } from '@/api/deployment'
import type { AppStage, Dashboard, DashboardProject } from '@/api/project'
import { appKindLabel, getDashboard } from '@/api/project'
import { getPublishRequest } from '@/api/publishRequest'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonList from '@/components/common/skeleton/SkeletonList.vue'
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import AppCategoryBadge from '@/components/project/AppCategoryBadge.vue'
import AppStageBadge from '@/components/project/AppStageBadge.vue'
import DevDeployStatusIndicator from '@/components/project/DevDeployStatusIndicator.vue'
import NewAppGuideDialog from '@/components/project/NewAppGuideDialog.vue'
import ReviewCommentDialog, {
  REVIEW_LABELS,
  type ReviewComment,
} from '@/components/project/ReviewCommentDialog.vue'

/** 새 앱은 포털에서 만들지 않고 Codex · Claude Code의 기획 스킬로 만들므로, 버튼은 안내 창을 엽니다. */
const guideOpen = ref(false)

type StageFilter = 'ALL' | Exclude<AppStage, 'STOPPED'>

/** 행 오른쪽 접속 버튼. 공개 앱이나 확인용 앱을 포털 본문에서 열고, 열 주소가 없으면 누를 수 없게 두고 이유를 툴팁으로 보여 줍니다. */
type AccessAction =
  | { kind: 'open'; label: string; href: string; preview: boolean }
  | { kind: 'disabled'; label: string; reason: string }

const dashboard = ref<Dashboard | null>(null)
const loadError = ref('')
const filter = ref<StageFilter>('ALL')

const tiles = computed(() => {
  const summary = dashboard.value?.summary
  return [
    { filter: 'ALL', label: '전체', count: summary?.total ?? 0 },
    { filter: 'DEVELOPING', label: '만드는 중', count: summary?.developing ?? 0 },
    { filter: 'PENDING_REVIEW', label: '승인 대기', count: summary?.pendingReview ?? 0 },
    { filter: 'OPERATING', label: '운영 중', count: summary?.operating ?? 0 },
  ] satisfies { filter: StageFilter; label: string; count: number }[]
})

const projects = computed(() =>
  (dashboard.value?.projects ?? [])
    .filter((project) => filter.value === 'ALL' || project.stage === filter.value)
    .map((project) => ({
      project,
      access: accessAction(project),
      returned: returnedRequest(project),
    })),
)

// 폐기되지 않은 앱은 내 프로젝트 상한까지 만들 수 있습니다(PROJ-04, 기본 5개). 다 차면 새 앱 만들기를 막습니다.
const projectLimit = computed(() => dashboard.value?.summary.projectLimit ?? 0)
const limitReached = computed(
  () => dashboard.value !== null && dashboard.value.summary.total >= projectLimit.value,
)

/**
 * 공개된 앱(운영 중, 업데이트 승인 대기 포함)은 공개 주소를, 아직 공개 전이면 확인용 주소를 엽니다.
 * 확인용 주소는 공개 주소와 헷갈리지 않게 이름에 「확인용」을 붙이고, 확인용 배포 전이면 누를 수 없습니다.
 */
function accessAction(project: DashboardProject): AccessAction {
  const appKind = appKindLabel(project.type)
  if (project.status === 'OPERATING') {
    return { kind: 'open', label: `${appKind} 접속하기`, href: project.serviceUrl, preview: false }
  }
  if (project.stage === 'STOPPED') {
    return { kind: 'disabled', label: `${appKind} 접속하기`, reason: '중지된 앱입니다' }
  }
  if (project.devDeployed) {
    return {
      kind: 'open',
      label: `확인용 ${appKind} 접속하기`,
      href: project.devServiceUrl,
      preview: true,
    }
  }
  return { kind: 'disabled', label: `${appKind} 접속하기`, reason: '확인용 배포 전입니다' }
}

type ReturnedRequest = NonNullable<DashboardProject['latestPublishRequest']> & {
  status: 'CHANGE_REQUIRED' | 'REJECTED'
}

function isReturned(request: DashboardProject['latestPublishRequest']): request is ReturnedRequest {
  return request?.status === 'CHANGE_REQUIRED' || request?.status === 'REJECTED'
}

/** 지난 공개 요청을 돌려받았으면(보완 요청, 없앤 판정인 반려의 지난 기록) 그 요청. 새로 심사 중이면 null입니다. */
function returnedRequest(project: DashboardProject): ReturnedRequest | null {
  if (project.stage === 'PENDING_REVIEW') return null
  return isReturned(project.latestPublishRequest) ? project.latestPublishRequest : null
}

/** 돌려받은 공개 요청은 이름 아래에 알립니다. */
function reviewNotice(request: ReturnedRequest): string {
  return request.status === 'CHANGE_REQUIRED'
    ? '보완 요청을 받았습니다. 고친 뒤 다시 공개 요청을 보내 주세요.'
    : '지난 공개 요청이 반려되었습니다.'
}

/**
 * 공개 요청마다 받아 온 승인자 의견. 대시보드 응답(PROJ-08)에는 의견이 없으므로
 * 「의견 보기」를 누를 때 공개 요청 상세(DEP-14)에서 받아 옵니다.
 */
type CommentLoad =
  { state: 'loading' } | { state: 'loaded'; comment: string } | { state: 'error'; message: string }

const comments = ref<Record<number, CommentLoad>>({})

async function loadComment(publishRequestId: number) {
  const current = comments.value[publishRequestId]
  if (current && current.state !== 'error') return
  comments.value[publishRequestId] = { state: 'loading' }
  try {
    const detail = await getPublishRequest(publishRequestId)
    comments.value[publishRequestId] = {
      state: 'loaded',
      comment: detail.reviewerComment ?? '의견 없음',
    }
  } catch (error) {
    comments.value[publishRequestId] = {
      state: 'error',
      message:
        error instanceof ApiError
          ? error.message
          : '심사 의견을 불러오지 못했습니다. 다시 시도해 주세요.',
    }
  }
}

/** 결과와 결정 일시는 대시보드 응답에서, 의견은 받아 온 값에서 채웁니다. */
function reviewOf(request: ReturnedRequest): ReviewComment | null {
  const load = comments.value[request.publishRequestId]
  if (load?.state !== 'loaded') return null
  return {
    result: REVIEW_LABELS[request.status],
    decidedAt: request.closedAt ? formatDateTime(request.closedAt) : null,
    comment: load.comment,
  }
}

function commentError(request: ReturnedRequest): string {
  const load = comments.value[request.publishRequestId]
  return load?.state === 'error' ? load.message : ''
}

async function load() {
  loadError.value = ''
  try {
    dashboard.value = await getDashboard()
  } catch (error) {
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '앱 만들기 화면을 불러오지 못했습니다. 다시 시도해 주세요.'
  }
}

/** 목록을 그대로 두고 다시 읽습니다. 실패하면 마지막으로 받은 값을 그대로 보여 줍니다. */
async function refresh() {
  try {
    dashboard.value = await getDashboard()
  } catch {
    // 다음에 다시 읽습니다.
  }
}

// 확인용 배포가 빌드 · 반영 중인 앱이 있는 동안 목록을 다시 읽어 상태 아이콘을 바꿉니다(S15P31A406-290).
useStatusPolling(() => {
  const running = (dashboard.value?.projects ?? []).flatMap(({ latestDevDeployment: latest }) =>
    latest && isDevDeployInProgress(latest.status)
      ? [`${latest.deploymentId}:${latest.status}`]
      : [],
  )
  return running.length ? running.join(',') : null
}, refresh)

onMounted(load)
</script>

<template>
  <div class="dashboard">
    <PageHeader title="앱 만들기" data-onboarding="dashboard">
      <template #description>
        <p class="x-fc--secondary hp-fs--sm">내가 담당한 앱의 진행 상황과 다음에 할 일을 봅니다.</p>
      </template>
      <template #actions>
        <div class="dashboard__create" data-onboarding="create">
          <x-button
            v-if="!limitReached"
            shape="solid"
            color="primary"
            icon="plus"
            text="새 앱 만들기"
            @click="guideOpen = true"
          />
          <template v-else>
            <x-button shape="solid" color="primary" icon="plus" text="새 앱 만들기" disabled />
            <span class="x-fc--secondary hp-fs--sm">
              앱은 {{ projectLimit }}개까지 만들 수 있습니다. 더 필요하면 관리자에게 요청하세요.
            </span>
          </template>
        </div>
      </template>
    </PageHeader>

    <NewAppGuideDialog v-model:open="guideOpen" />

    <p v-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>

    <template v-else-if="dashboard">
      <div class="dashboard__tiles" role="group" aria-label="앱 상태별 개수">
        <x-card
          v-for="tile in tiles"
          :key="tile.filter"
          clickable
          class="dashboard__tile"
          :class="{ 'dashboard__tile--selected': filter === tile.filter }"
          :aria-pressed="filter === tile.filter"
          @click="filter = tile.filter"
        >
          <span class="x-fc--secondary hp-fs--sm">{{ tile.label }}</span>
          <span class="dashboard__count">{{ tile.count }}</span>
        </x-card>
      </div>

      <x-page-contents>
        <x-box title="내 앱" data-onboarding="dashboard-projects">
          <div v-if="dashboard.projects.length === 0" class="dashboard__empty">
            <p class="hp-fw--bold">아직 만든 앱이 없습니다</p>
            <p class="x-fc--secondary">
              Codex · Claude Code에서 GSCode 기획 스킬로 기획하면 프로젝트와 저장소가 만들어집니다.
            </p>
            <x-button shape="solid" color="primary" text="새 앱 만들기" @click="guideOpen = true" />
          </div>
          <p v-else-if="projects.length === 0" class="dashboard__empty x-fc--secondary">
            이 상태의 앱이 없습니다.
          </p>
          <ul v-else class="dashboard__list">
            <li
              v-for="{ project, access, returned } in projects"
              :key="project.projectId"
              class="dashboard__row"
            >
              <div class="dashboard__main">
                <div class="dashboard__badges">
                  <AppStageBadge :stage="project.stage" :dev-deployed="project.devDeployed" />
                  <AppCategoryBadge :category="project.category" />
                  <DevDeployStatusIndicator
                    v-if="project.latestDevDeployment"
                    :status="project.latestDevDeployment.status"
                  />
                </div>
                <RouterLink
                  :to="{ name: 'app-detail', params: { projectId: project.projectId } }"
                  class="dashboard__name"
                >
                  {{ project.name }}
                </RouterLink>
                <p v-if="returned" class="x-fc--warning hp-fs--sm">
                  {{ reviewNotice(returned) }}
                  <!-- 의견은 다른 화면으로 옮기지 않고 창으로 보여 줍니다. 처음 열 때 받아 옵니다. -->
                  <ReviewCommentDialog
                    :review="reviewOf(returned)"
                    :loading="comments[returned.publishRequestId]?.state === 'loading'"
                    :error="commentError(returned)"
                    :publish-request-id="returned.publishRequestId"
                    @update:open="(open) => open && loadComment(returned.publishRequestId)"
                    @retry="loadComment(returned.publishRequestId)"
                  >
                    <template #trigger>
                      <button type="button" class="dashboard__comment" aria-haspopup="dialog">
                        의견 보기
                      </button>
                    </template>
                  </ReviewCommentDialog>
                </p>
              </div>
              <div class="dashboard__access">
                <x-button
                  v-if="access.kind === 'open'"
                  size="small"
                  :shape="access.preview ? 'border' : 'solid'"
                  :color="access.preview ? 'neutral' : 'primary'"
                  :text="access.label"
                  :to="appViewRoute(project.projectId, access.preview ? 'preview' : 'live')"
                />
                <DisabledReasonButton v-else :reason="access.reason">
                  {{ access.label }}
                </DisabledReasonButton>
              </div>
            </li>
          </ul>
        </x-box>
      </x-page-contents>
    </template>

    <LoadingRegion v-else label="앱 만들기 화면을 불러오는 중">
      <div class="dashboard__tiles">
        <x-card v-for="tile in 4" :key="tile" class="dashboard__tile">
          <x-skeleton width="56px" height="16px" />
          <x-skeleton width="40px" height="32px" />
        </x-card>
      </div>
      <x-page-contents>
        <x-box title="내 앱">
          <SkeletonList :rows="3" />
        </x-box>
      </x-page-contents>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.dashboard {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.dashboard__create {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--x-spacing-xs);
}
.dashboard__tiles {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-md);
}
.dashboard__tile {
  align-items: flex-start;
  gap: var(--x-spacing-xs);
}
.dashboard__tile--selected,
.dashboard__tile--selected:hover {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary-tint);
}
.dashboard__count {
  font-size: 20px;
  font-weight: 700;
  line-height: 28px;
}
.dashboard__empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-4xl) var(--x-spacing-xl);
  text-align: center;
}
.dashboard__list > li + li {
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.dashboard__row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-md) var(--x-spacing-lg);
  padding: var(--x-spacing-lg) 0;
}
.dashboard__main {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.dashboard__badges,
.dashboard__access {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.dashboard__name {
  align-self: flex-start;
  font-weight: 600;
}
.dashboard__name:hover,
.dashboard__comment {
  text-decoration: underline;
}
.dashboard__comment {
  padding: 0;
  border: 0;
  background: none;
  color: inherit;
  cursor: pointer;
}

@media (min-width: 768px) {
  .dashboard__tiles {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
