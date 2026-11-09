<script setup lang="ts">
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { RouteLocationRaw } from 'vue-router'
import { appViewRoute } from '@/lib/appFrame'
import { useStatusPolling } from '@/lib/useStatusPolling'
import { isDevDeployInProgress } from '@/api/deployment'
import type { ProjectDetail } from '@/api/project'
import { appKindLabel, getProject } from '@/api/project'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import ExternalLink from '@/components/common/ExternalLink.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import FavoriteToggle from '@/components/project/FavoriteToggle.vue'
import AccessScopeBadge from '@/components/project/AccessScopeBadge.vue'
import AppCategoryBadge from '@/components/project/AppCategoryBadge.vue'
import AppEnvSection from '@/components/project/AppEnvSection.vue'
import AppDatabaseSection from '@/components/project/AppDatabaseSection.vue'
import AppProgressDiagram from '@/components/project/AppProgressDiagram.vue'
import AppRollbackSection from '@/components/project/AppRollbackSection.vue'
import AppStopDialog from '@/components/project/AppStopDialog.vue'
import AppStageBadge, { stageOfStatus } from '@/components/project/AppStageBadge.vue'
import AppLogsSection from '@/components/project/AppLogsSection.vue'
import ProjectDeleteDialog from '@/components/project/ProjectDeleteDialog.vue'
import ProjectEditDialog from '@/components/project/ProjectEditDialog.vue'
import ProjectThumbnailCard from '@/components/project/ProjectThumbnailCard.vue'
import StoppedAppNotice from '@/components/project/StoppedAppNotice.vue'
import PublishWithdrawDialog from '@/components/project/PublishWithdrawDialog.vue'
import { APP_OWNER_VIEW_KEY, type AppDetailViewer } from '@/components/layout/appOwnerView'
import { moveToOps } from '@/router/movedToOps'
import { installEmbedFrame, notifyOpsAppDeleted } from '@/router/embed'

const props = defineProps<{
  projectId: number
}>()

/**
 * 제목 옆 주 버튼. 새 탭으로 서비스 열기, 화면 이동, 공개 심사 회수, 누를 수 없는 안내 중 하나입니다.
 * 아이콘은 「내 앱 관리」에서 같은 일을 하는 버튼과 맞춥니다.
 */
type PrimaryAction =
  | { kind: 'open'; label: string; href: string; icon: string }
  | { kind: 'link'; label: string; to: RouteLocationRaw; icon: string }
  | { kind: 'withdraw'; label: string; icon: string }
  | { kind: 'disabled'; label: string; icon: string }

const router = useRouter()
/** 운영 관리 서비스 상세의 iframe(앱 상세 탭) 안인지. 위치 표시는 운영 관리가 보여 줍니다(S15P31A406-497). */
const embedded = useRoute().meta.embed === true
const { info } = getSession()
const project = ref<ProjectDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')

/** 담당 현업자에게만 저장소 연결·배포 버튼을 보여 줍니다. 실제 권한은 API가 다시 확인합니다. */
const isOwner = computed(
  () => project.value !== null && info.value?.memberId === String(project.value.owner.memberId),
)
const isAdmin = info.value?.roles.includes('ADMIN') === true
/** 이름·설명 수정(PROJ-05)과 삭제(PROJ-09)는 담당 현업자와 관리자가 합니다. */
const canEdit = computed(() => isOwner.value || isAdmin)
/**
 * 위치 표시의 첫 항목. 제작자는 왼쪽 메뉴처럼 앱 만들기에서, 나머지(관리자 포함)는 앱 스토어에서 들어온 것으로 봅니다.
 * 관리자의 앱 관리는 운영 관리로 옮겼습니다(S15P31A406-306).
 */
const breadcrumbs = computed(() =>
  embedded
    ? []
    : [
        isOwner.value
          ? { label: '앱 만들기', to: { name: 'dashboard' } }
          : { label: '앱 스토어', to: { name: 'app-store' } },
      ],
)
const editOpen = ref(false)
const deleteOpen = ref(false)
const withdrawOpen = ref(false)
const stopOpen = ref(false)
const isOperating = computed(() => project.value?.status === 'OPERATING')
/** 운영 중지(PROJ-16)가 진행 중인지. 서버가 담당자 · 관리자에게만 true를 줍니다(S15P31A406-240). */
const isStopping = computed(() => isOperating.value && project.value?.stopping === true)
/** 운영 중지 안내 문구. 앱 DB가 없으면 백업을 건너뛰므로 백업 이야기를 빼고 알립니다. */
const stoppingNotice = computed(() =>
  project.value?.appDatabase?.enabled === true
    ? '서비스 주소를 닫고 앱 DB를 백업하는 중입니다. 끝나면 담당 현업자에게 알림을 보냅니다.'
    : '서비스 주소를 닫고 실행을 멈추는 중입니다. 끝나면 담당 현업자에게 알림을 보냅니다.',
)
/** 일부 공개 앱이 고른 대상(S15P31A406-424). 서버가 담당 현업자 · 관리자에게만 줍니다. 사용자는 수만 보여 줍니다. */
const accessScopeTargetsText = computed(() => {
  const targets = project.value?.accessScopeTargets
  if (!targets) return ''
  return [
    ...targets.departments,
    ...(targets.memberCount ? [`사용자 ${targets.memberCount}명`] : []),
  ].join(', ')
})

// 단계별 버튼 문구. 제목 옆 주 버튼과 「내 앱 관리」가 같은 말을 씁니다.
const appKind = computed(() => (project.value ? appKindLabel(project.value.type) : ''))
/** 확인용 배포를 한 번이라도 했는지. 단계 배지와 확인용 배포 버튼 문구가 같은 기준을 씁니다. */
const devDeployed = computed(() => !!project.value?.developImageName)
/** 확인용 배포 버튼. 한 번 배포한 뒤에는 「다시 배포」로 부릅니다(S15P31A406-246). */
const devDeployLabel = computed(() =>
  devDeployed.value ? '다시 배포' : `${appKind.value} 화면을 플랫폼에서 확인하기`,
)
const PUBLISH_LABEL = '전체 공개 요청하기'
const WITHDRAW_LABEL = '심사 회수'
/** 공개 심사 중에는 확인용 배포를 막습니다. 심사관이 보는 확인용 화면이 바뀌기 때문입니다(서버는 ERR-DEP-08로 거절). */
const UNDER_REVIEW_REASON = '공개 심사 중에는 확인용 배포를 할 수 없습니다'

/** 승인 대기 중인 공개 요청. 있으면 단계 배지가 「승인 대기」입니다. */
const pendingRequest = computed(() => project.value?.pendingPublishRequest ?? null)
/** 심사 회수(DEP-05)는 요청자만 할 수 있습니다. */
const isRequester = computed(
  () =>
    pendingRequest.value !== null &&
    info.value?.memberId === String(pendingRequest.value.requesterId),
)

/**
 * 확인용 버전이 있으면 공개를 요청할 수 있습니다. 공개된 버전과 같아도 공개 범위 · 사용 데이터를 바꾸거나
 * 중지된 앱을 다시 운영하려고 요청할 수 있습니다(S15P31A406-423).
 * 심사 중인 요청이 있으면 그 요청을 회수해야 새로 요청할 수 있고, 중단된 앱은 중단 뒤 다시 배포해야 받습니다(ERR-DEP-14).
 */
const canRequestPublish = computed(() => {
  const app = project.value
  if (!app?.developImageName || pendingRequest.value) return false
  return app.status !== 'STOPPED' || app.stop?.redeployed === true
})

/**
 * 앱 단계(확인용 배포 › 공개 요청 › 운영)에서 지금 할 일 하나를 제목 옆에 둡니다.
 * 제작자가 아닌 관리자는 관리하러 온 사람이라 두지 않고, 다른 사람에게는 운영 중인 앱의 접속 버튼만 둡니다.
 */
const primaryAction = computed<PrimaryAction | null>(() => {
  const app = project.value
  if (!app || (isAdmin && !isOwner.value)) return null
  if (app.status === 'OPERATING') {
    return {
      kind: 'open',
      label: `${appKind.value} 접속하기`,
      href: app.serviceUrl,
      icon: 'browser',
    }
  }
  if (!isOwner.value) return null
  // 확인용 배포와 공개 요청은 저장소가 있는 담당 현업자만 합니다(「내 앱 관리」와 같은 조건).
  // 중단된 앱도 고쳐서 다시 배포하고 공개 요청할 수 있습니다(S15P31A406-399).
  const stopped = app.status === 'STOPPED'
  if ((app.status !== 'DEVELOPING' && !stopped) || !app.repoUrl) {
    return { kind: 'disabled', label: '아직 공개 전입니다', icon: 'lock-01' }
  }
  const params = { projectId: props.projectId }
  if (pendingRequest.value) {
    return isRequester.value
      ? { kind: 'withdraw', label: WITHDRAW_LABEL, icon: 'reverse-left' }
      : { kind: 'disabled', label: '공개 심사 중입니다', icon: 'hourglass-01' }
  }
  if (canRequestPublish.value) {
    return {
      kind: 'link',
      label: PUBLISH_LABEL,
      to: { name: 'publish-request', params },
      icon: 'send-01',
    }
  }
  return {
    kind: 'link',
    // 담당자가 스스로 운영을 중지한 앱은 고칠 문제가 없으므로 「다시 배포」라고 부릅니다(S15P31A406-240).
    label: stopped && app.stop?.byAdmin ? '고쳐서 다시 배포' : devDeployLabel.value,
    to: { name: 'dev-deploy', params },
    icon: 'rocket-01',
  }
})

// 왼쪽 메뉴에 보는 사람의 자리를 알려 줍니다. 받기 전에는 null, 못 받으면 앱 스토어로 둡니다.
const setOwnerView = inject(APP_OWNER_VIEW_KEY, null)
watch(
  (): AppDetailViewer | null => {
    if (!project.value && !notFound.value && !loadError.value) return null
    return project.value && isOwner.value ? 'owner' : 'visitor'
  },
  (viewer) => setOwnerView?.(viewer),
  { immediate: true },
)

async function load() {
  try {
    project.value = await getProject(props.projectId)
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      notFound.value = true
    } else {
      loadError.value =
        error instanceof ApiError ? error.message : '앱을 불러오지 못했습니다. 다시 시도해 주세요.'
    }
  }
}

/** 화면을 그대로 두고 앱만 다시 읽습니다. 실패하면 마지막으로 받은 값을 그대로 보여 줍니다. */
async function refresh() {
  try {
    project.value = await getProject(props.projectId)
  } catch {
    // 다음에 다시 읽습니다.
  }
}

// 확인용 배포가 빌드 · 반영 중인 동안 앱을 다시 읽어 진행 단계의 상태를 바꿉니다(S15P31A406-290).
// 운영 중지가 진행 중인 동안에도 다시 읽어, 끝나면 중지된 앱의 안내로 바꿉니다(S15P31A406-240).
useStatusPolling(() => {
  const latest = project.value?.latestDevDeployment
  if (latest && isDevDeployInProgress(latest.status))
    return `${latest.deploymentId}:${latest.status}`
  return isStopping.value ? 'stopping' : null
}, refresh)

/**
 * 삭제하면 이 주소는 더 이상 없으므로 앱 만들기로 돌아갑니다. 남의 앱을 지운 관리자는 운영 관리의 운영 현황으로 돌아갑니다
 * (S15P31A406-306). 운영 관리 주소(VITE_OPS_URL)가 없으면 앱 만들기입니다.
 * 운영 관리의 iframe 안이면 운영 관리에 알려 운영 관리가 운영 현황으로 옮깁니다(S15P31A406-497).
 */
async function onDeleted() {
  if (embedded) {
    notifyOpsAppDeleted(props.projectId)
    return
  }
  if (isAdmin && !isOwner.value && !moveToOps('/services')) return
  await router.replace({ name: 'dashboard' })
}

onMounted(load)

// 운영 관리 iframe 안이면 iframe 높이를 내용에 맞추고 대화상자를 보이는 영역에 띄우도록 운영 관리와 주고받습니다(S15P31A406-497).
let uninstallEmbedFrame: (() => void) | null = null
onMounted(() => {
  if (embedded) uninstallEmbedFrame = installEmbedFrame(props.projectId)
})
onBeforeUnmount(() => uninstallEmbedFrame?.())
</script>

<template>
  <div class="app-detail">
    <template v-if="project">
      <PageHeader :title="project.name" :breadcrumbs="breadcrumbs">
        <!-- 즐겨찾기는 운영 중인 앱만 더할 수 있고, 이미 즐겨찾기한 앱은 중지돼도 뺄 수 있게 둡니다. -->
        <template v-if="project.status === 'OPERATING' || project.favorite" #title-after>
          <FavoriteToggle
            :project-id="project.projectId"
            :name="project.name"
            :favorite="project.favorite"
            size="medium"
          />
        </template>
        <template #description>
          <div class="app-detail__badges">
            <AppStageBadge
              :stage="stageOfStatus(project.status, !!pendingRequest)"
              :dev-deployed="devDeployed"
            />
            <AppCategoryBadge :category="project.category" />
            <!-- 공개 범위(S15P31A406-424)는 운영에 공개한 적이 있는 앱만 보여 줍니다. -->
            <AccessScopeBadge
              v-if="project.deployImageName"
              :scope="project.accessScope ?? 'COMPANY_WIDE'"
            />
          </div>
        </template>
        <template #actions>
          <div class="app-detail__header-actions" data-testid="header-actions">
            <x-button v-if="canEdit" icon="edit-01" text="수정" @click="editOpen = true" />
            <x-button
              v-if="primaryAction?.kind === 'open'"
              shape="solid"
              color="primary"
              :icon="primaryAction.icon"
              :text="primaryAction.label"
              :to="appViewRoute(project.projectId, 'live')"
            />
            <x-button
              v-else-if="primaryAction?.kind === 'link'"
              shape="solid"
              color="primary"
              :icon="primaryAction.icon"
              :text="primaryAction.label"
              :to="primaryAction.to"
            />
            <x-button
              v-else-if="primaryAction?.kind === 'withdraw'"
              shape="solid"
              color="warning"
              :icon="primaryAction.icon"
              :text="primaryAction.label"
              @click="withdrawOpen = true"
            />
            <x-button
              v-else-if="primaryAction"
              shape="solid"
              color="primary"
              :icon="primaryAction.icon"
              :text="primaryAction.label"
              disabled
            />
          </div>
        </template>
      </PageHeader>

      <ProjectEditDialog
        v-if="canEdit"
        v-model:open="editOpen"
        :project="project"
        @saved="project = $event"
      />
      <ProjectDeleteDialog
        v-if="canEdit"
        v-model:open="deleteOpen"
        :project="project"
        @deleted="onDeleted"
      />
      <PublishWithdrawDialog
        v-if="isOwner"
        v-model:open="withdrawOpen"
        :publish-request-id="pendingRequest?.publishRequestId ?? null"
        @changed="load"
      />
      <AppStopDialog v-if="isOwner" v-model:open="stopOpen" :project="project" @changed="refresh" />

      <NoticeBox v-if="isStopping" title="운영을 중지하고 있습니다">
        <p class="hp-fs--sm">{{ stoppingNotice }}</p>
      </NoticeBox>

      <!-- 중단 사유와 할 일은 서버가 담당 현업자와 관리자에게만 줍니다(S15P31A406-399). -->
      <StoppedAppNotice v-if="project.stop" :stop="project.stop" />

      <!-- 확인용 주소와 승인자 의견은 「내 앱 관리」 · 「관리 정보」처럼 담당 현업자와 관리자에게만 보여 줍니다. -->
      <AppProgressDiagram
        :project="project"
        :show-private="isOwner || isAdmin"
        @changed="refresh"
      />

      <div class="app-detail__columns">
        <div class="app-detail__column">
          <x-page-contents>
            <x-box title="소개">
              <p class="hp-pre">{{ project.description || '설명이 없습니다.' }}</p>
            </x-box>
          </x-page-contents>
          <ProjectThumbnailCard
            :project="project"
            :can-edit="canEdit"
            @changed="project = { ...project, thumbnailUrl: $event }"
          />
          <!-- 환경 변수(S15P31A406-115)는 담당 현업자가 고치고, 관리자는 목록만 봅니다. -->
          <AppEnvSection v-if="isOwner || isAdmin" :project="project" :editable="isOwner" />
          <!-- 앱 DB(S15P31A406-348)는 담당 현업자가 SQL을 실행하고, 관리자는 상태 · 스키마 · 기록만 봅니다. 앱 DB를 쓸 수 없는 앱이면 그리지 않습니다. -->
          <AppDatabaseSection v-if="isOwner || isAdmin" :project="project" :editable="isOwner" />
          <!-- 이전 버전으로 되돌리기(DEP-12 · 13)는 운영 중인 앱의 담당 현업자와 관리자가 합니다. -->
          <AppRollbackSection
            v-if="(isOwner || isAdmin) && isOperating"
            :project="project"
            @changed="refresh"
          />
        </div>

        <div class="app-detail__column">
          <x-page-contents>
            <x-box title="정보">
              <dl class="app-detail__info">
                <dt>담당 현업자</dt>
                <dd>{{ project.owner.name }}</dd>
                <dt>서비스 주소</dt>
                <dd class="hp-break">
                  <ExternalLink :href="project.serviceUrl" />
                </dd>
                <template v-if="accessScopeTargetsText">
                  <dt>공개 대상</dt>
                  <dd data-testid="access-scope-targets">{{ accessScopeTargetsText }}</dd>
                </template>
                <dt>사용 데이터</dt>
                <dd>
                  <template v-if="project.dataSources.length">
                    {{ project.dataSources.map((source) => source.displayName).join(', ') }}
                  </template>
                  <span v-else class="x-fc--secondary">없음</span>
                </dd>
              </dl>
            </x-box>
          </x-page-contents>

          <!-- 관리자는 제작자가 아니어도 확인용 주소 · 저장소를 봅니다. 배포 버튼은 담당 현업자에게만 둡니다. -->
          <x-page-contents v-if="isOwner || isAdmin">
            <x-box :title="isOwner ? '내 앱 관리' : '관리 정보'" contents-gap="medium">
              <dl class="app-detail__info">
                <dt>확인용 주소</dt>
                <dd class="hp-break">
                  <ExternalLink :href="project.devServiceUrl" />
                </dd>
                <dt>저장소</dt>
                <dd class="hp-break">
                  <ExternalLink :href="project.repoWebUrl">{{
                    project.repoUrl ?? '연결 전'
                  }}</ExternalLink>
                </dd>
              </dl>
              <template v-if="isOwner">
                <x-divider />
                <div class="app-detail__actions">
                  <x-button
                    v-if="!project.repoUrl"
                    shape="solid"
                    color="primary"
                    icon="branch"
                    text="저장소 연결"
                    :to="{ name: 'project-repository', params: { projectId } }"
                  />
                  <template v-else>
                    <x-button
                      icon="stars-01"
                      text="Codex에서 개발 이어가기"
                      :to="{ name: 'project-repository', params: { projectId } }"
                    />
                    <x-button
                      icon="stars-01"
                      text="Claude Code에서 개발 이어가기"
                      :to="{
                        name: 'project-repository',
                        params: { projectId },
                        query: { client: 'claude' },
                      }"
                    />
                    <DisabledReasonButton v-if="pendingRequest" :reason="UNDER_REVIEW_REASON">
                      <x-icon icon="rocket-01" />{{ devDeployLabel }}
                    </DisabledReasonButton>
                    <x-button
                      v-else
                      icon="rocket-01"
                      :text="devDeployLabel"
                      :to="{ name: 'dev-deploy', params: { projectId } }"
                    />
                    <x-button
                      v-if="isRequester"
                      shape="solid"
                      color="warning"
                      icon="reverse-left"
                      :text="WITHDRAW_LABEL"
                      @click="withdrawOpen = true"
                    />
                    <x-button
                      v-else-if="canRequestPublish"
                      shape="solid"
                      color="primary"
                      icon="send-01"
                      :text="PUBLISH_LABEL"
                      :to="{ name: 'publish-request', params: { projectId } }"
                    />
                  </template>
                  <!-- 고칠 수 없는 문제는 이 앱이 골라진 문의 쓰기로 관리자에게 알립니다(S15P31A406-434). -->
                  <x-button
                    icon="message-question-circle"
                    text="관리자에게 문의"
                    :to="{ name: 'inquiry-new', query: { projectId } }"
                  />
                  <!-- 운영 중지(PROJ-16, S15P31A406-240)는 운영 중인 앱에만 둡니다. 진행 중이면 다시 누를 수 없습니다. -->
                  <DisabledReasonButton v-if="isStopping" reason="운영 중지가 진행 중입니다">
                    <x-icon icon="stop-circle" />운영 중지하기
                  </DisabledReasonButton>
                  <x-button
                    v-else-if="isOperating"
                    color="error"
                    icon="stop-circle"
                    text="운영 중지하기"
                    @click="stopOpen = true"
                  />
                </div>
              </template>
            </x-box>
          </x-page-contents>

          <!-- 서버 로그(S15P31A406-337)는 담당 현업자와 관리자가 봅니다. -->
          <AppLogsSection v-if="isOwner || isAdmin" :project="project" />

          <x-page-contents v-if="canEdit">
            <x-box title="이관 · 삭제" contents-gap="medium">
              <p class="x-fc--secondary">
                이관은 GitLab 저장소만 그대로 두고 새 이름 · 서비스 주소 · 배포 방식의 프로젝트로
                옮기며, 앱 DB 데이터는 옮기지 않고 지웁니다. 삭제는 실행 중인 앱, 화면 파일,
                저장소까지 지우며 되돌릴 수 없습니다.
              </p>
              <x-divider />
              <div class="app-detail__actions app-detail__actions--end">
                <x-button
                  v-if="project.repoUrl"
                  icon="switch-horizontal"
                  text="이관"
                  :to="{ name: 'project-transfer', params: { projectId } }"
                />
                <x-button color="error" icon="trash-01" text="삭제" @click="deleteOpen = true" />
              </div>
            </x-box>
          </x-page-contents>
        </div>
      </div>
    </template>

    <template v-else-if="notFound">
      <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">삭제되었거나 잘못된 주소입니다.</p>
    </template>

    <template v-else-if="loadError">
      <PageHeader title="앱 상세" :breadcrumbs="breadcrumbs" />
      <p role="alert" class="x-fc--error">{{ loadError }}</p>
    </template>

    <LoadingRegion v-else label="앱을 불러오는 중">
      <SkeletonPageHeader action />
      <SkeletonCard :lines="0">
        <div class="app-detail__skeleton-steps">
          <div v-for="step in 4" :key="step" class="app-detail__skeleton-step">
            <x-skeleton shape="circle" width="32px" height="32px" />
            <x-skeleton width="64px" height="16px" />
          </div>
        </div>
      </SkeletonCard>
      <div class="app-detail__columns">
        <SkeletonCard :lines="3" />
        <SkeletonCard :lines="3" />
      </div>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.app-detail,
.app-detail__column {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
  min-width: 0;
}
.app-detail__badges,
.app-detail__header-actions,
.app-detail__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.app-detail__actions--end {
  justify-content: flex-end;
}
.app-detail__columns {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-lg);
}
.app-detail__info {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  row-gap: var(--x-spacing-sm);
}
.app-detail__info dt {
  color: var(--x-color-fg-secondary);
}
.app-detail__skeleton-steps {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-lg);
}
.app-detail__skeleton-step {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--x-spacing-sm);
}

@media (min-width: 768px) {
  .app-detail__skeleton-steps {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (min-width: 1024px) {
  .app-detail__columns {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  }
}
</style>
