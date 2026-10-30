<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { DataSource } from '@/api/dataSource'
import { listDataSources } from '@/api/dataSource'
import type { ProjectDetail } from '@/api/project'
import { appKindLabel, getProject } from '@/api/project'
import {
  commitBullets,
  imageVersion,
  listReleaseCommits,
  requestRelease,
} from '@/api/publishRequest'
import { ApiError } from '@/api/http'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'

const props = defineProps<{
  projectId: number
}>()

// 서버(ReleaseDeployRequest)와 같은 변경 내역 길이 제한
const CHANGE_LOG_MAX_LENGTH = 2000

// 화면을 연 뒤 다시 개발 배포해서 확인용 버전이 바뀌었을 때 받는 오류 코드(409)
const IMAGE_CHANGED = 'ERR-DEP-09'

const router = useRouter()

const project = ref<ProjectDetail | null>(null)
/** 고를 수 있는 데이터 소스 전부(DS-01). 관리자가 등록한 것 중에서만 고릅니다. */
const dataSources = ref<DataSource[]>([])
const notFound = ref(false)
const loadError = ref('')
const changeLog = ref('')
/** 커밋 제목으로 채운 변경 내역. 사용자가 고치지 않았을 때만 다시 채웁니다. */
const prefilledChangeLog = ref('')
const changeLogNotice = ref('')
const promptCopied = ref(false)
const dataSourceQuery = ref('')
const dataSourceIds = ref<number[]>([])
const submitting = ref(false)
const changeLogInvalid = ref(false)
const errorMessage = ref('')

/** 이미 공개한 앱이면 업데이트입니다. 업데이트도 처음 공개와 같이 승인을 거칩니다. */
const isUpdate = computed(() => project.value?.deployImageName != null)

/** 공개를 요청할 수 있는 상태: 확인용 배포를 마쳤고, 그 버전이 아직 공개되지 않았습니다. */
const canRequest = computed(
  () =>
    project.value?.developImageName != null &&
    project.value.developImageName !== project.value.deployImageName,
)

/** 직전 승인에서 승인되어 운영 데이터 권한을 받은 데이터 소스 */
const grantedIds = computed(
  () =>
    new Set(
      project.value?.dataSources
        .filter((source) => source.grantedAt !== null)
        .map((source) => source.dataSourceId) ?? [],
    ),
)

/** 고른 데이터 소스 중 권한을 아직 받지 않은(신규) 것. 승인자가 심사하고, 승인되면 권한이 생깁니다. */
const newDataSourceCount = computed(
  () => dataSourceIds.value.filter((id) => !grantedIds.value.has(id)).length,
)

/** 이름·설명·테이블명(버킷)에 검색어가 들어간 데이터 소스 */
const filteredDataSources = computed(() => {
  const query = dataSourceQuery.value.trim().toLowerCase()
  if (query === '') {
    return dataSources.value
  }
  return dataSources.value.filter((source) =>
    [source.displayName, source.description, source.key].some((text) =>
      text?.toLowerCase().includes(query),
    ),
  )
})

/** 고른 데이터 소스 이름. 목록에 없는(관리자가 지운) 앱 데이터 소스도 이름을 보여 줍니다. */
const selectedDataSourceNames = computed(() => {
  const names = new Map<number, string>()
  project.value?.dataSources.forEach((source) => names.set(source.dataSourceId, source.displayName))
  dataSources.value.forEach((source) => names.set(source.dataSourceId, source.displayName))
  return dataSourceIds.value.map((id) => names.get(id) ?? `데이터 소스 ${id}`)
})

/** 위치 표시. 확인용 배포 화면처럼 앱 만들기에서 시작하고, 앱을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() => appSubpageBreadcrumbs(project.value))

const approvalNotice = computed(() => {
  const subject = isUpdate.value ? '운영 중인 앱의 업데이트도' : '처음 공개하는 앱은'
  return `${subject} 배포 승인을 거친 뒤 공개됩니다.`
})

/**
 * AI 도구에 붙여 넣을 변경 내역 작성 프롬프트. 배포 스킬(gscode-deploy)의 변경 내용 초안 규칙
 * (마지막 공개 이후 커밋, 사용자 관점 3~6줄, 2000자, 비밀값·사내 주소·개인정보 금지)과 맞춥니다.
 */
const changeLogPrompt = computed(
  () =>
    `GSCode 앱 「${project.value?.name ?? ''}」의 공개 요청 화면에 붙여 넣을 변경 내역을 써 줘. ` +
    '마지막 공개 이후(처음 공개면 처음부터) 커밋을 보고, 무엇이 바뀌었고 사용자가 무엇을 할 수 있게 됐는지 ' +
    `승인자가 읽기 쉽게 글머리표 3~6줄, ${CHANGE_LOG_MAX_LENGTH}자 이내로 정리해 줘. ` +
    '비밀값, 사내 시스템 주소, 개인정보는 넣지 마. 공개 요청은 내가 포털에서 보낼 테니 글만 보여 줘.',
)

function isSelected(dataSourceId: number) {
  return dataSourceIds.value.includes(dataSourceId)
}

function toggleDataSource(dataSourceId: number) {
  dataSourceIds.value = isSelected(dataSourceId)
    ? dataSourceIds.value.filter((id) => id !== dataSourceId)
    : [...dataSourceIds.value, dataSourceId]
}

async function loadProject() {
  project.value = await getProject(props.projectId)
}

/**
 * 변경 내역 기본값을 이전 공개 이후 커밋 제목(DEP-15)으로 채웁니다. 사용자가 고친 내용은 덮어쓰지 않고,
 * 커밋을 찾지 못하면(오류) 비워 두고 직접 쓰게 합니다.
 */
async function fillChangeLog() {
  const imageName = project.value?.developImageName
  if (!canRequest.value || !imageName) {
    return
  }
  try {
    const result = await listReleaseCommits(props.projectId)
    const edited = changeLog.value !== '' && changeLog.value !== prefilledChangeLog.value
    if (result.imageName !== imageName || result.commits.length === 0 || edited) {
      return
    }
    const { text, truncated } = commitBullets(result.commits, CHANGE_LOG_MAX_LENGTH)
    changeLog.value = text
    prefilledChangeLog.value = text
    const since = result.firstRelease ? '앱을 만든 뒤' : '지난 공개 이후'
    changeLogNotice.value =
      truncated || result.truncated
        ? `${since} 커밋이 많아 최근 커밋 제목만 채웠습니다. 승인자가 읽기 쉽게 고쳐 주세요.`
        : `${since} 커밋 제목으로 채웠습니다. 승인자가 읽기 쉽게 고쳐 주세요.`
  } catch {
    // 기본값일 뿐이므로 알리지 않고 비워 둡니다.
  }
}

async function copyChangeLogPrompt() {
  try {
    await navigator.clipboard.writeText(changeLogPrompt.value)
    promptCopied.value = true
  } catch {
    promptCopied.value = false
  }
}

async function load() {
  try {
    const [, sources] = await Promise.all([loadProject(), listDataSources()])
    dataSources.value = sources
    // 앱에 등록한 데이터 소스를 모두 쓰는 것으로 시작하고, 더하거나 뺄 수 있게 합니다.
    dataSourceIds.value = project.value?.dataSources.map((source) => source.dataSourceId) ?? []
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      notFound.value = true
    } else {
      loadError.value =
        error instanceof ApiError ? error.message : '앱을 불러오지 못했습니다. 다시 시도해 주세요.'
    }
    return
  }
  await fillChangeLog()
}

async function submit() {
  const imageName = project.value?.developImageName
  if (!imageName || submitting.value) {
    return
  }
  const log = changeLog.value.trim()
  if (log === '') {
    changeLogInvalid.value = true
    errorMessage.value = '변경 내역을 적어 주세요. 승인자가 심사할 때 읽습니다.'
    return
  }

  changeLogInvalid.value = false
  errorMessage.value = ''
  submitting.value = true
  try {
    const requested = await requestRelease(props.projectId, {
      imageName,
      changeLog: log,
      dataSourceIds: dataSourceIds.value,
    })
    await router.push({
      name: 'publish-request-status',
      params: { publishRequestId: requested.publishRequestId },
    })
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError
        ? error.message
        : '공개 요청을 보내지 못했습니다. 다시 시도해 주세요.'
    if (error instanceof ApiError && error.code === IMAGE_CHANGED) {
      // 확인용 버전이 바뀌었으므로 새 버전을 보여 주고 다시 확인하게 합니다. 고치지 않은 기본값은 새 버전 기준으로 다시 채웁니다.
      await loadProject()
        .then(fillChangeLog)
        .catch(() => undefined)
    }
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="publish">
    <template v-if="project">
      <PageHeader title="공개 요청" :breadcrumbs="breadcrumbs">
        <template #description>
          <p class="x-fc--secondary hp-fs--sm">
            {{ project.name }} · 확인한 버전을 사내 사용자에게 공개하도록 요청합니다.
          </p>
        </template>
      </PageHeader>

      <!-- 승인 진행 단계(요청 › 배포 승인 › 공개)는 요청을 보낸 뒤 요청 현황 화면에서 보여 줍니다. -->
      <div class="publish__body">
        <x-page-contents v-if="!project.developImageName">
          <x-box title="공개할 버전이 없습니다" contents-gap="medium" align="start">
            <p>
              확인용 배포를 마친 버전만 공개를 요청할 수 있습니다. 확인용 배포를 먼저 해 주세요.
            </p>
            <x-button
              shape="solid"
              color="primary"
              icon="rocket-01"
              text="확인용 배포하러 가기"
              :to="{ name: 'dev-deploy', params: { projectId: project.projectId } }"
            />
          </x-box>
        </x-page-contents>

        <x-page-contents v-else-if="project.developImageName === project.deployImageName">
          <x-box title="이미 공개된 버전입니다" contents-gap="medium" align="start">
            <p>
              확인용 주소에 떠 있는 버전({{ imageVersion(project.developImageName) }})이 지금 공개된
              버전과 같습니다. 고친 뒤 확인용 배포를 먼저 해 주세요.
            </p>
            <x-button
              shape="solid"
              color="primary"
              icon="rocket-01"
              text="확인용 배포하러 가기"
              :to="{ name: 'dev-deploy', params: { projectId: project.projectId } }"
            />
          </x-box>
        </x-page-contents>

        <x-page-contents v-else>
          <div class="publish__field">
            <div class="publish__field publish__field--tight">
              <span class="hp-fw--bold">배포할 버전</span>
              <x-badge color="neutral" class="hp-fit">
                {{ imageVersion(project.developImageName) }}
              </x-badge>
              <p class="x-fc--secondary hp-fs--sm">
                지금 확인용 주소에 떠 있는 버전
                <template v-if="project.deployImageName">
                  · 운영 중 {{ imageVersion(project.deployImageName) }}
                </template>
              </p>
              <!-- 마이그레이션이 30초를 넘으면 공개 승인 때 쓰기 잠금이 길어진다고 알립니다(ADR 0035 14절). -->
              <p
                v-if="project.appDatabase?.migrationWarning"
                role="note"
                class="publish__warning hp-fs--sm"
              >
                {{ project.appDatabase.migrationWarning }}
              </p>
            </div>
            <x-button
              class="hp-fit"
              trailing-icon="link-external-01"
              :href="project.devServiceUrl"
              target="_blank"
            >
              {{ appKindLabel(project.type) }} 화면 확인하기<span class="sr-only"
                >(새 탭에서 열림)</span
              >
            </x-button>
          </div>

          <div class="publish__field">
            <div class="publish__label-row">
              <x-input-label for="change-log">변경 내역</x-input-label>
              <x-button
                size="small"
                :icon="promptCopied ? 'check' : 'copy-01'"
                :text="promptCopied ? '프롬프트를 복사했습니다' : 'AI에게 맡길 프롬프트 복사'"
                @click="copyChangeLogPrompt"
              />
              <span role="status" class="sr-only">
                {{ promptCopied ? 'AI 도구에 붙여 넣을 프롬프트를 클립보드에 복사했습니다.' : '' }}
              </span>
            </div>
            <x-text-area
              id="change-log"
              v-model="changeLog"
              :rows="6"
              :maxlength="CHANGE_LOG_MAX_LENGTH"
              counter
              helper-text="승인자가 심사할 때 읽습니다."
              :aria-invalid="changeLogInvalid ? 'true' : undefined"
              placeholder="예: 지역·기간 필터 추가, 전년 동기 대비 증감률 열 추가"
            />
            <p v-if="changeLogNotice" class="x-fc--secondary hp-fs--sm">
              {{ changeLogNotice }}
            </p>
          </div>

          <fieldset class="publish__field publish__fieldset">
            <legend class="publish__legend hp-fw--bold">사용 데이터</legend>
            <p class="x-fc--secondary hp-fs--sm">
              앱에 등록한 데이터 소스가 골라져 있습니다. 「사용」을 눌러 더하거나 뺍니다.
            </p>
            <x-search-field
              v-model="dataSourceQuery"
              aria-label="데이터 소스 찾기"
              aria-controls="data-source-list"
              placeholder="이름, 설명, 테이블명으로 찾기"
            />
            <div class="publish__sources" data-testid="data-source-scroll">
              <ul id="data-source-list" aria-label="데이터 소스 목록" class="publish__source-list">
                <li
                  v-for="source in filteredDataSources"
                  :key="source.dataSourceId"
                  :data-selected="isSelected(source.dataSourceId) || undefined"
                  class="publish__source"
                  :class="{ 'publish__source--selected': isSelected(source.dataSourceId) }"
                >
                  <div class="publish__source-text">
                    <DataSourceSummary
                      :data-source="source"
                      :is-new="
                        isSelected(source.dataSourceId) && !grantedIds.has(source.dataSourceId)
                      "
                    />
                    <p v-if="source.description" class="x-fc--secondary hp-fs--sm">
                      {{ source.description }}
                    </p>
                  </div>
                  <x-button
                    :id="`data-source-${source.dataSourceId}`"
                    size="small"
                    :shape="isSelected(source.dataSourceId) ? 'solid' : 'border'"
                    :color="isSelected(source.dataSourceId) ? 'primary' : 'neutral'"
                    :icon="isSelected(source.dataSourceId) ? 'check' : undefined"
                    :aria-pressed="isSelected(source.dataSourceId)"
                    @click="toggleDataSource(source.dataSourceId)"
                  >
                    <span class="sr-only">{{ source.displayName }}</span>
                    사용
                  </x-button>
                </li>
              </ul>
              <p v-if="dataSources.length === 0" class="publish__source-empty x-fc--secondary">
                고를 수 있는 데이터 소스가 없습니다.
              </p>
              <p
                v-else-if="filteredDataSources.length === 0"
                class="publish__source-empty x-fc--secondary"
              >
                「{{ dataSourceQuery.trim() }}」에 맞는 데이터 소스가 없습니다.
              </p>
            </div>
            <div class="publish__selected" aria-live="polite" data-testid="selected-data-sources">
              <p v-if="selectedDataSourceNames.length === 0">사용하는 데이터 없음</p>
              <p v-else>
                <span class="hp-fw--medium"
                  >사용하는 데이터 {{ selectedDataSourceNames.length }}개</span
                >
                · {{ selectedDataSourceNames.join(', ') }}
              </p>
              <p v-if="newDataSourceCount > 0" class="x-fc--secondary hp-fs--sm">
                새로 쓰는 데이터 {{ newDataSourceCount }}개는 승인되면 읽기 권한이 생깁니다.
              </p>
            </div>
          </fieldset>

          <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
            {{ errorMessage }}
          </p>
          <x-footer>
            <template #left>
              <p class="x-fc--secondary hp-fs--sm">{{ approvalNotice }}</p>
            </template>
            <x-button
              shape="solid"
              color="primary"
              icon="send-01"
              text="요청 보내기"
              :disabled="submitting"
              @click="submit"
            />
          </x-footer>
        </x-page-contents>
      </div>
    </template>

    <template v-else-if="notFound">
      <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">삭제되었거나 잘못된 주소입니다.</p>
    </template>

    <template v-else-if="loadError">
      <PageHeader title="공개 요청" :breadcrumbs="breadcrumbs" />
      <p role="alert" class="x-fc--error">{{ loadError }}</p>
    </template>

    <LoadingRegion v-else label="앱을 불러오는 중">
      <SkeletonPageHeader />
      <div class="publish__body">
        <SkeletonCard :header="false" :lines="6" />
      </div>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.publish__warning {
  padding: var(--x-spacing-xs) var(--x-spacing-sm);
  border-radius: var(--x-radius-md);
  background: var(--x-color-bg-warning-tint);
  color: var(--x-color-fg-highlight);
}
.publish,
.publish__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.publish__body {
  max-width: 768px;
}
.publish__field {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.publish__field--tight {
  gap: var(--x-spacing-2xs);
}
.publish__label-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.publish__fieldset {
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}
.publish__legend {
  padding: 0;
}
.publish__sources {
  height: 256px;
  overflow-y: auto;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.publish__source-list > li + li {
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.publish__source {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
}
.publish__source--selected {
  background: var(--x-color-bg-primary-tint);
}
.publish__source-text {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.publish__source-empty {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
}
.publish__selected {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
</style>
