<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { ExternalLinkIcon, PlusIcon } from '@lucide/vue'
import type { AppStage, Dashboard, DashboardProject } from '@/api/project'
import { appKindLabel, getDashboard } from '@/api/project'
import { ApiError } from '@/api/http'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import AppCategoryBadge from '@/components/project/AppCategoryBadge.vue'
import AppStageBadge from '@/components/project/AppStageBadge.vue'
import NewAppGuideDialog from '@/components/project/NewAppGuideDialog.vue'

// 1인당 폐기되지 않은 앱은 최대 5개입니다(PROJ-04). 다 차면 새 앱 만들기를 막습니다.
const MAX_PROJECTS = 5

/** 새 앱은 포털에서 만들지 않고 Codex · Claude Code의 기획 스킬로 만들므로, 버튼은 안내 창을 엽니다. */
const guideOpen = ref(false)

type StageFilter = 'ALL' | Exclude<AppStage, 'STOPPED'>

/** 행 오른쪽 접속 버튼. 공개 주소나 확인용 주소를 새 탭으로 열고, 열 주소가 없으면 누를 수 없게 둡니다. */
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
    .map((project) => ({ project, access: accessAction(project) })),
)

const limitReached = computed(() => (dashboard.value?.summary.total ?? 0) >= MAX_PROJECTS)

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

/** 다음 할 일 말고도 늘 할 수 있는 확인용 배포(다시 배포, 운영 중인 앱의 업데이트) */
function canRedeploy(project: DashboardProject): boolean {
  return (
    project.repoUrl !== null &&
    project.stage !== 'STOPPED' &&
    project.stage !== 'PENDING_REVIEW' &&
    (project.devDeployed || project.stage === 'OPERATING')
  )
}

/** 지난 공개 요청이 돌려받은 경우 이름 아래에 알립니다. */
function reviewNotice(project: DashboardProject): string {
  const status = project.latestPublishRequest?.status
  if (project.stage === 'PENDING_REVIEW') return ''
  if (status === 'CHANGE_REQUIRED')
    return '보완 요청을 받았습니다. 고친 뒤 다시 공개 요청을 보내 주세요.'
  if (status === 'REJECTED') return '지난 공개 요청이 반려되었습니다.'
  return ''
}

async function load() {
  loadError.value = ''
  try {
    dashboard.value = await getDashboard()
  } catch (error) {
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '대시보드를 불러오지 못했습니다. 다시 시도해 주세요.'
  }
}

onMounted(load)
</script>

<template>
  <PageHeader title="대시보드">
    <template #description>
      <p class="text-caption text-muted-foreground">
        내가 담당한 앱의 진행 상황과 다음에 할 일을 봅니다.
      </p>
    </template>
    <template #actions>
      <div class="flex flex-col items-end gap-1">
        <Button v-if="!limitReached" size="lg" @click="guideOpen = true">
          <PlusIcon aria-hidden="true" />새 앱 만들기
        </Button>
        <template v-else>
          <Button size="lg" disabled><PlusIcon aria-hidden="true" />새 앱 만들기</Button>
          <span class="text-caption text-muted-foreground">
            앱은 한 사람당 {{ MAX_PROJECTS }}개까지 만들 수 있습니다.
          </span>
        </template>
      </div>
    </template>
  </PageHeader>

  <NewAppGuideDialog v-model:open="guideOpen" />

  <p v-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

  <template v-else-if="dashboard">
    <div class="grid grid-cols-2 gap-3 md:grid-cols-4" role="group" aria-label="앱 상태별 개수">
      <button
        v-for="tile in tiles"
        :key="tile.filter"
        type="button"
        :aria-pressed="filter === tile.filter"
        :class="
          cn(
            'flex flex-col items-start gap-1 rounded-xl border bg-card px-5 py-4 text-left hover:bg-muted',
            filter === tile.filter && 'border-primary bg-primary/5 hover:bg-primary/5',
          )
        "
        @click="filter = tile.filter"
      >
        <span class="text-caption text-muted-foreground">{{ tile.label }}</span>
        <span class="text-page-title font-bold">{{ tile.count }}</span>
      </button>
    </div>

    <SectionCard title="내 앱" body-class="gap-0 p-0">
      <div
        v-if="dashboard.projects.length === 0"
        class="flex flex-col items-center gap-3 px-6 py-12 text-center"
      >
        <p class="font-bold">아직 만든 앱이 없습니다</p>
        <p class="text-muted-foreground">
          Codex · Claude Code에서 GSCode 기획 스킬로 기획하면 프로젝트와 저장소가 만들어집니다.
        </p>
        <Button @click="guideOpen = true">새 앱 만들기</Button>
      </div>
      <p v-else-if="projects.length === 0" class="px-6 py-10 text-center text-muted-foreground">
        이 상태의 앱이 없습니다.
      </p>
      <ul v-else class="divide-y">
        <li
          v-for="{ project, access } in projects"
          :key="project.projectId"
          class="flex flex-wrap items-center gap-x-4 gap-y-3 px-6 py-4"
        >
          <div class="flex min-w-0 flex-1 flex-col gap-1.5">
            <div class="flex flex-wrap items-center gap-2">
              <AppStageBadge :stage="project.stage" :dev-deployed="project.devDeployed" />
              <AppCategoryBadge :category="project.category" />
            </div>
            <RouterLink
              :to="{ name: 'app-detail', params: { projectId: project.projectId } }"
              class="self-start font-bold hover:underline"
            >
              {{ project.name }}
            </RouterLink>
            <p v-if="reviewNotice(project)" class="text-caption text-warning-soft-foreground">
              {{ reviewNotice(project) }}
              <RouterLink
                v-if="project.latestPublishRequest"
                :to="{
                  name: 'publish-request-status',
                  params: { publishRequestId: project.latestPublishRequest.publishRequestId },
                }"
                class="underline"
              >
                의견 보기
              </RouterLink>
            </p>
          </div>
          <div class="flex items-center gap-2">
            <Button v-if="canRedeploy(project)" as-child variant="ghost" size="sm">
              <RouterLink :to="{ name: 'dev-deploy', params: { projectId: project.projectId } }">
                {{ project.stage === 'OPERATING' ? '업데이트' : '다시 배포' }}
              </RouterLink>
            </Button>
            <Button
              v-if="access.kind === 'open'"
              as-child
              :variant="access.preview ? 'outline' : 'default'"
              size="sm"
            >
              <a :href="access.href" target="_blank" rel="noopener noreferrer">
                {{ access.label }}<ExternalLinkIcon aria-hidden="true" />
                <span class="sr-only">(새 탭에서 열림)</span>
              </a>
            </Button>
            <template v-else>
              <span
                :id="`access-note-${project.projectId}`"
                class="text-caption text-muted-foreground"
              >
                {{ access.reason }}
              </span>
              <Button
                variant="outline"
                size="sm"
                disabled
                :aria-describedby="`access-note-${project.projectId}`"
              >
                {{ access.label }}
              </Button>
            </template>
          </div>
        </li>
      </ul>
    </SectionCard>
  </template>
</template>
