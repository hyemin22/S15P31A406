<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { appViewRoute } from '@/lib/appFrame'
import type { Branch, ProjectDetail } from '@/api/project'
import { getProject, listBranches } from '@/api/project'
import type { DeploymentStarted } from '@/api/deployment'
import { requestDevDeploy } from '@/api/deployment'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'

const props = defineProps<{
  projectId: number
}>()

// 고른 브랜치가 그 사이 GitLab에서 지워졌을 때 받는 오류 코드(404)
const REF_NOT_FOUND = 'ERR-DEP-02'
// 그 사이 공개 요청을 보내 심사 중일 때 받는 오류 코드(409)
const UNDER_REVIEW = 'ERR-DEP-08'
/** 공개 심사 중에는 심사관이 보는 확인용 화면이 바뀌지 않도록 확인용 배포를 막습니다. 앱 상세와 같은 문구입니다. */
const UNDER_REVIEW_REASON = '공개 심사 중에는 확인용 배포를 할 수 없습니다'

/** 테스트 DB를 쓰면 보여 주는 안내(ADR 0035 6절). MCP request_dev_deploy 설명과 같은 문구입니다. */
const TEST_DB_NOTICE =
  '확인용 배포마다 테스트 DB를 공개 데이터로 새로 만듭니다. 지금 테스트 DB에 넣은 데이터는 지워집니다'
/** 공개 DB가 있는 앱은 앱 전용 DB를 끌 수 없습니다(ERR-ADB-10). */
const PUBLIC_DB_REASON = '공개 DB가 있는 앱은 테스트 DB를 끌 수 없습니다'

// 화면 명세(DEP-01)의 「Codex에서 하기」 프롬프트
const CODEX_PROMPT =
  'npm run gscode:check로 로컬 검사를 하고, 통과하면 GSCode MCP로 확인용 배포를 요청해 줘. ' +
  '끝나면 확인용 주소를 알려 주고, 실패하면 원인과 고칠 방법을 먼저 보여 줘.'

const project = ref<ProjectDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')
const branches = ref<Branch[]>([])
const branchError = ref('')
const gitRef = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const started = ref<DeploymentStarted | null>(null)
const copied = ref(false)
/** 「테스트 DB 사용」 선택. 앱을 불러오면 지금 설정으로 맞춥니다. */
const useTestDb = ref(false)

/** 백엔드가 있는 앱(FE_BE)이고 서버에서 앱 전용 DB를 켤 수 있을 때만 선택을 보여 줍니다. 이미 켠 앱은 늘 보여 줍니다. */
const appDatabase = computed(() => project.value?.appDatabase ?? null)
const showTestDb = computed(
  () => !!appDatabase.value && (appDatabase.value.available || appDatabase.value.enabled),
)
/** 공개 DB가 있으면 끌 수 없으므로 선택을 막습니다. */
const testDbLocked = computed(() => !!appDatabase.value?.publicDatabase && useTestDb.value)

/**
 * 중단된 앱도 고쳐서 확인용 배포를 할 수 있습니다(S15P31A406-399). 확인용 주소만 다시 열리고 공개 주소는 닫힌 채입니다.
 * 운영 관리 작업(중단 · 복구 · 삭제)이 진행 중이면 서버가 ERR-SVC-01로 거절하고, 그 문구를 거절 안내로 보여 줍니다.
 */
const stopped = computed(() => project.value?.status === 'STOPPED')

/** 승인 대기 중인 공개 요청이 있으면 요청 버튼을 막습니다. */
const underReview = computed(() => !!project.value?.pendingPublishRequest)
const canSubmit = computed(() => gitRef.value !== '' && !submitting.value && !underReview.value)

/** 위치 표시. 이 화면은 앱 제작자만 쓰므로 앱 만들기에서 시작하고, 앱을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() => appSubpageBreadcrumbs(project.value))

function messageOf(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

async function loadBranches() {
  branchError.value = ''
  try {
    branches.value = await listBranches(props.projectId)
    // 고른 브랜치가 없어졌으면 기본 브랜치(맨 앞)로 돌아갑니다.
    if (!branches.value.some((branch) => branch.name === gitRef.value)) {
      gitRef.value = branches.value[0]?.name ?? ''
    }
  } catch (error) {
    branches.value = []
    gitRef.value = ''
    branchError.value = messageOf(error, '브랜치를 불러오지 못했습니다. 다시 시도해 주세요.')
  }
}

async function load() {
  try {
    project.value = await getProject(props.projectId)
    useTestDb.value = project.value.appDatabase?.enabled ?? false
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      notFound.value = true
    } else {
      loadError.value = messageOf(error, '앱을 불러오지 못했습니다. 다시 시도해 주세요.')
    }
    return
  }
  await loadBranches()
}

async function reloadProject() {
  try {
    project.value = await getProject(props.projectId)
  } catch {
    // 다시 불러오지 못해도 서버가 보낸 오류 문구는 이미 보여 주고 있습니다.
  }
}

async function submit() {
  if (!canSubmit.value) {
    return
  }
  errorMessage.value = ''
  submitting.value = true
  try {
    // 지금 설정과 다를 때만 켜기·끄기를 보냅니다.
    const current = appDatabase.value?.enabled ?? false
    const change = showTestDb.value && useTestDb.value !== current ? useTestDb.value : undefined
    started.value = await requestDevDeploy(props.projectId, gitRef.value, change)
  } catch (error) {
    errorMessage.value = messageOf(error, '확인용 배포를 요청하지 못했습니다. 다시 시도해 주세요.')
    if (error instanceof ApiError && error.code === REF_NOT_FOUND) {
      await loadBranches()
    }
    // 화면을 연 뒤 공개 요청을 보냈으면 앱을 다시 불러와 심사 중 안내로 바꿉니다.
    if (error instanceof ApiError && error.code === UNDER_REVIEW) {
      await reloadProject()
    }
  } finally {
    submitting.value = false
  }
}

async function copyPrompt() {
  await navigator.clipboard.writeText(CODEX_PROMPT)
  copied.value = true
}

onMounted(load)
</script>

<template>
  <div class="dev-deploy">
    <template v-if="project">
      <PageHeader title="확인용 배포" :breadcrumbs="breadcrumbs">
        <template #description>
          <p class="x-fc--secondary hp-fs--sm">고른 브랜치를 검사·빌드해 확인용 주소에 올립니다.</p>
        </template>
      </PageHeader>

      <div class="dev-deploy__columns">
        <x-page-contents v-if="started">
          <x-box title="확인용 배포를 시작했습니다" contents-gap="medium">
            <div class="dev-deploy__row">
              <x-status-badge color="info">대기 중</x-status-badge>
              <span class="x-fc--secondary hp-fs--sm">{{ gitRef }}</span>
            </div>
            <p>
              검사 › 빌드 › Lint 검사 › 테스트 › 이미지 저장 › 보안 검사 › 확인용 배포 순서로
              진행합니다. 끝나면 아래 주소에서 확인하고 공개 요청을 보낼 수 있습니다.
            </p>
            <RouterLink
              :to="{ name: 'app-detail', params: { projectId: project.projectId } }"
              class="dev-deploy__link"
            >
              앱 상세에서 진행 상황 보기
            </RouterLink>
            <RouterLink :to="appViewRoute(project.projectId, 'preview')" class="dev-deploy__link">
              확인용 앱 열기
            </RouterLink>
            <p class="x-fc--secondary hp-fs--sm">배포 ID {{ started.deploymentId }}</p>
          </x-box>
        </x-page-contents>

        <x-page-contents v-else>
          <div class="dev-deploy__field">
            <span class="hp-fw--bold">앱</span>
            <p>{{ project.name }}</p>
          </div>

          <div class="dev-deploy__field">
            <span id="branch-label" class="hp-fw--bold">브랜치 · 커밋</span>
            <p v-if="branchError" role="alert" class="x-fc--error">{{ branchError }}</p>
            <p v-else-if="branches.length === 0" class="x-fc--secondary">
              저장소에 브랜치가 없습니다.
            </p>
            <div
              v-else
              class="dev-deploy__branches"
              role="radiogroup"
              aria-labelledby="branch-label"
            >
              <!-- 카드 어디를 눌러도 고르게 하고, 키보드는 안쪽 라디오가 맡습니다. -->
              <div
                v-for="branch in branches"
                :key="branch.name"
                class="dev-deploy__choice"
                :class="{ 'dev-deploy__choice--selected': gitRef === branch.name }"
                @click="gitRef = branch.name"
              >
                <x-radio
                  :id="`branch-${branch.name}`"
                  v-model="gitRef"
                  name="branch"
                  :value="branch.name"
                  :description="`${formatDateTime(branch.lastCommit.committedAt)} · ${branch.lastCommit.title}`"
                >
                  <span class="hp-fw--medium">
                    {{ branch.name }} · {{ branch.lastCommit.shortSha }}
                    <span v-if="branch.isDefault" class="x-fc--secondary hp-fs--sm">기본</span>
                  </span>
                </x-radio>
              </div>
            </div>
          </div>

          <div v-if="showTestDb" class="dev-deploy__field">
            <span class="hp-fw--bold">테스트 DB</span>
            <x-checkbox
              :model-value="useTestDb"
              text="테스트 DB 사용"
              :disabled="testDbLocked"
              aria-describedby="test-db-notice"
              @update:model-value="useTestDb = $event === true"
            />
            <p v-if="useTestDb" id="test-db-notice" role="note" class="x-fc--secondary hp-fs--sm">
              {{ TEST_DB_NOTICE }}.
              <template v-if="testDbLocked">{{ PUBLIC_DB_REASON }}.</template>
            </p>
          </div>

          <NoticeBox v-if="stopped" title="중단된 앱입니다">
            <p class="hp-fs--sm">
              고쳐서 배포하면 확인용 주소만 다시 열리고 공개 주소는 닫힌 채입니다. 확인한 뒤 공개
              요청이 승인되면 새 버전으로 다시 운영합니다. 중단 중에 배포하면 삭제 예정일이 90일
              뒤로 미뤄집니다.
            </p>
          </NoticeBox>
          <NoticeBox v-if="underReview">
            <p class="hp-fs--sm">
              {{ UNDER_REVIEW_REASON }}. 앱 상세에서 심사를 회수하면 다시 배포할 수 있습니다.
            </p>
          </NoticeBox>
          <NoticeBox v-else-if="errorMessage" tone="error">
            <p class="hp-fs--sm">{{ errorMessage }}</p>
          </NoticeBox>
          <x-footer>
            <DisabledReasonButton v-if="underReview" :reason="UNDER_REVIEW_REASON">
              확인용 배포
            </DisabledReasonButton>
            <x-button
              v-else
              shape="solid"
              color="primary"
              icon="rocket-01"
              text="확인용 배포"
              :disabled="!canSubmit"
              @click="submit"
            />
          </x-footer>
        </x-page-contents>

        <x-page-contents>
          <x-box title="Codex에서 하기">
            <div class="dev-deploy__prompt">
              <div class="dev-deploy__prompt-head">
                <span class="dev-deploy__prompt-title x-fc--secondary hp-fs--sm">
                  <x-icon icon="stars-01" size="xs" />
                  Codex에 입력
                </span>
                <x-button
                  size="small"
                  icon="copy-01"
                  :text="copied ? '복사했습니다' : '복사'"
                  @click="copyPrompt"
                />
              </div>
              <p>{{ CODEX_PROMPT }}</p>
            </div>
          </x-box>
        </x-page-contents>
      </div>
    </template>

    <template v-else-if="notFound">
      <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">삭제되었거나 잘못된 주소입니다.</p>
    </template>

    <template v-else-if="loadError">
      <PageHeader title="확인용 배포" :breadcrumbs="breadcrumbs" />
      <p role="alert" class="x-fc--error">{{ loadError }}</p>
    </template>

    <LoadingRegion v-else label="앱을 불러오는 중">
      <SkeletonPageHeader />
      <div class="dev-deploy__columns">
        <SkeletonCard :lines="4" />
        <SkeletonCard :lines="2" />
      </div>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.dev-deploy {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.dev-deploy__columns {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-lg);
}
.dev-deploy__row,
.dev-deploy__prompt-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.dev-deploy__prompt-head {
  justify-content: space-between;
}
.dev-deploy__link {
  align-self: flex-start;
  color: var(--x-color-fg-primary);
}
.dev-deploy__link:hover {
  text-decoration: underline;
}
.dev-deploy__field,
.dev-deploy__branches {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.dev-deploy__choice {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  cursor: pointer;
}
.dev-deploy__choice--selected {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary-tint);
}
.dev-deploy__prompt {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.dev-deploy__prompt-title {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}

@media (min-width: 1024px) {
  .dev-deploy__columns {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  }
}
</style>
