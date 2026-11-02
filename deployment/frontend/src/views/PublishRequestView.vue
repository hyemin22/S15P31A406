<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { AccessScopeDepartment, AccessScopeMember } from '@/api/accessScope'
import { findMember, listDepartments, memberLabel } from '@/api/accessScope'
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
import DataSourceSchema from '@/components/dataSource/DataSourceSchema.vue'
import DataSourceSummary from '@/components/dataSource/DataSourceSummary.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'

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

/** 공개 범위. 이전 요청 값을 채우지 않고 요청할 때마다 비어 있는 상태로 시작합니다. */
const scopeCompanyWide = ref(false)
const scopeByDepartment = ref(false)
const scopeByMember = ref(false)
/** 고를 수 있는 부서. 「부서 선택」을 처음 켤 때 불러옵니다. */
const departments = ref<AccessScopeDepartment[] | null>(null)
const departmentsLoadError = ref('')
const selectedDepartments = ref<string[]>([])
/** 사용자 확인 입력. 직원 목록을 모으지 못하도록 이름과 사번이 모두 맞는 한 명만 찾습니다(S15P31A406-428). */
const memberName = ref('')
const memberEmployeeNo = ref('')
/** 마지막 확인 결과. 확인 전이거나 입력을 바꾸면 null, 찾지 못하면 member가 null입니다. */
const memberLookup = ref<{ member: AccessScopeMember | null } | null>(null)
const memberLooking = ref(false)
const selectedMembers = ref<AccessScopeMember[]>([])
/** 공개 범위 자리별 오류. 서버 field error(accessScope, accessScope.departments, accessScope.memberIds)도 여기에 둡니다. */
const scopeError = ref('')
const departmentsError = ref('')
const membersError = ref('')

/** 이미 공개한 앱이면 업데이트입니다. 업데이트도 처음 공개와 같이 승인을 거칩니다. */
const isUpdate = computed(() => project.value?.deployImageName != null)

/** 공개를 요청할 수 있는 상태: 확인용 배포를 마쳤습니다. 공개된 버전과 같은 버전도 요청할 수 있습니다. */
const canRequest = computed(() => project.value?.developImageName != null)

/**
 * 확인용 버전이 지금 공개된 버전과 같습니다. 코드는 그대로이고 공개 범위 · 사용 데이터만 바뀌어 심사하며,
 * 중지된 앱은 승인되면 지금 버전으로 다시 운영합니다(S15P31A406-423).
 */
const sameVersion = computed(
  () =>
    project.value?.developImageName != null &&
    project.value.developImageName === project.value.deployImageName,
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

const departmentItems = computed(() =>
  (departments.value ?? []).map((entry) => ({
    text: entry.department,
    value: entry.department,
  })),
)

const selectedMemberIds = computed(() => new Set(selectedMembers.value.map((m) => m.memberId)))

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

async function loadDepartments() {
  departmentsLoadError.value = ''
  try {
    departments.value = await listDepartments()
  } catch (error) {
    departmentsLoadError.value =
      error instanceof ApiError
        ? error.message
        : '부서 목록을 불러오지 못했습니다. 다시 시도해 주세요.'
  }
}

watch(scopeByDepartment, (enabled) => {
  if (enabled && departments.value === null) {
    void loadDepartments()
  }
})

// 고친 자리의 오류는 지웁니다. 어느 것이든 고르면 「하나 이상 고르세요」도 지웁니다.
watch([scopeCompanyWide, scopeByDepartment, scopeByMember], () => {
  scopeError.value = ''
})
watch([scopeByDepartment, selectedDepartments], () => {
  departmentsError.value = ''
})
watch([scopeByMember, selectedMembers], () => {
  membersError.value = ''
})

const canLookupMember = computed(
  () => memberName.value.trim() !== '' && memberEmployeeNo.value.trim() !== '',
)

// 입력을 바꾸면 지난 확인 결과는 지웁니다.
watch([memberName, memberEmployeeNo], () => {
  memberLookup.value = null
})

async function lookupMember() {
  if (!canLookupMember.value || memberLooking.value) {
    return
  }
  memberLooking.value = true
  membersError.value = ''
  try {
    const result = await findMember(memberName.value, memberEmployeeNo.value)
    memberLookup.value = { member: result.found ? result.member : null }
  } catch (error) {
    memberLookup.value = null
    membersError.value =
      error instanceof ApiError
        ? error.message
        : '사용자를 확인하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    memberLooking.value = false
  }
}

/** 확인한 사용자를 공개 범위에 더하고 다음 사람을 입력하도록 칸을 비웁니다. */
function addMember(member: AccessScopeMember) {
  if (!selectedMemberIds.value.has(member.memberId)) {
    selectedMembers.value = [...selectedMembers.value, member]
  }
  memberName.value = ''
  memberEmployeeNo.value = ''
}

function removeMember(memberId: number) {
  selectedMembers.value = selectedMembers.value.filter((m) => m.memberId !== memberId)
}

function removeDepartment(department: string) {
  selectedDepartments.value = selectedDepartments.value.filter((name) => name !== department)
}

/** 공개 범위를 검사해 자리마다 오류를 적고, 보낼 수 있으면 true입니다. */
function validateScope(): boolean {
  scopeError.value =
    scopeCompanyWide.value || scopeByDepartment.value || scopeByMember.value
      ? ''
      : '공개 범위를 하나 이상 고르세요.'
  departmentsError.value =
    scopeByDepartment.value && selectedDepartments.value.length === 0
      ? '공개할 부서를 하나 이상 고르세요.'
      : ''
  membersError.value =
    scopeByMember.value && selectedMembers.value.length === 0
      ? '공개할 사용자를 찾아 한 명 이상 더하세요.'
      : ''
  return scopeError.value === '' && departmentsError.value === '' && membersError.value === ''
}

/** 서버가 알려 준 공개 범위 field error를 해당 자리에 보여 줍니다. */
function showScopeFieldErrors(error: ApiError) {
  for (const { field, reason } of error.fields) {
    if (field.startsWith('accessScope.departments')) {
      departmentsError.value = reason
    } else if (field.startsWith('accessScope.memberIds')) {
      membersError.value = reason
    } else if (field.startsWith('accessScope')) {
      scopeError.value = reason
    }
  }
}

async function loadProject() {
  project.value = await getProject(props.projectId)
}

/**
 * 변경 내역 기본값을 이전 공개 이후 커밋 제목(DEP-15)으로 채웁니다. 사용자가 고친 내용은 덮어쓰지 않고,
 * 커밋을 찾지 못하면(오류) 비워 두고 직접 쓰게 합니다. 공개된 버전과 같은 버전이면 바뀐 커밋이 없어 부르지 않습니다.
 */
async function fillChangeLog() {
  const imageName = project.value?.developImageName
  if (!canRequest.value || sameVersion.value || !imageName) {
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
  changeLogInvalid.value = log === ''
  const scopeValid = validateScope()
  if (changeLogInvalid.value) {
    errorMessage.value = '변경 내역을 적어 주세요. 승인자가 심사할 때 읽습니다.'
    return
  }
  if (!scopeValid) {
    errorMessage.value = '공개 범위를 확인해 주세요.'
    return
  }

  errorMessage.value = ''
  submitting.value = true
  try {
    const requested = await requestRelease(props.projectId, {
      imageName,
      changeLog: log,
      dataSourceIds: dataSourceIds.value,
      accessScope: {
        companyWide: scopeCompanyWide.value,
        departments: scopeByDepartment.value ? selectedDepartments.value : [],
        memberIds: scopeByMember.value ? selectedMembers.value.map((m) => m.memberId) : [],
      },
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
    if (error instanceof ApiError) {
      showScopeFieldErrors(error)
    }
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
              <NoticeBox
                v-if="sameVersion"
                title="코드는 공개된 버전과 같습니다"
                data-testid="same-version-notice"
              >
                <p class="hp-fs--sm">
                  공개 범위 · 사용 데이터만 바뀌어 심사합니다.
                  <template v-if="project.status === 'STOPPED'"
                    >승인되면 이 버전으로 다시 운영됩니다.</template
                  >
                  <template v-else>승인되어도 운영 중인 화면과 데이터는 그대로입니다.</template>
                </p>
              </NoticeBox>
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
              :placeholder="
                sameVersion
                  ? '예: 공개 범위를 생산기획팀으로 좁히고 일별 재고 데이터를 더함'
                  : '예: 지역·기간 필터 추가, 전년 동기 대비 증감률 열 추가'
              "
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
                    <DataSourceSchema
                      v-if="source.dataSchemaFormat"
                      :data-source-id="source.dataSourceId"
                      :display-name="source.displayName"
                      :format="source.dataSchemaFormat"
                    />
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

          <fieldset class="publish__field publish__fieldset" aria-describedby="access-scope-help">
            <legend class="publish__legend hp-fw--bold">공개 범위</legend>
            <p id="access-scope-help" class="x-fc--secondary hp-fs--sm">
              공개 주소를 열 수 있는 대상을 고릅니다. 여러 개 고를 수 있습니다.
            </p>
            <div class="publish__scope-options" data-testid="access-scope-options">
              <x-checkbox id="scope-company-wide" v-model="scopeCompanyWide" text="사내 전체" />
              <x-checkbox id="scope-department" v-model="scopeByDepartment" text="부서 선택" />
              <x-checkbox id="scope-member" v-model="scopeByMember" text="사용자 선택" />
            </div>
            <p v-if="scopeError" id="access-scope-error" class="x-helper-text x-helper-text--error">
              {{ scopeError }}
            </p>

            <div v-if="scopeByDepartment" class="publish__scope-target">
              <span id="scope-department-label" class="hp-fw--medium">부서</span>
              <p v-if="departmentsLoadError" class="x-fc--error hp-fs--sm">
                {{ departmentsLoadError }}
              </p>
              <x-multi-dropdown
                v-else
                v-model="selectedDepartments"
                aria-labelledby="scope-department-label"
                :items="departmentItems"
                :placeholder="departments === null ? '부서 목록을 불러오는 중' : '부서 고르기'"
                msg-no-data="고를 수 있는 부서가 없습니다."
                data-testid="scope-department-dropdown"
              />
              <div
                v-if="selectedDepartments.length > 0"
                class="publish__chips"
                aria-label="고른 부서"
                role="list"
              >
                <span v-for="name in selectedDepartments" :key="name" role="listitem">
                  <x-chip
                    :text="name"
                    leading-icon="building-01"
                    remove-button
                    @delete="removeDepartment(name)"
                  />
                </span>
              </div>
              <p v-if="departmentsError" class="x-helper-text x-helper-text--error">
                {{ departmentsError }}
              </p>
            </div>

            <div v-if="scopeByMember" class="publish__scope-target">
              <span id="scope-member-label" class="hp-fw--medium">사용자</span>
              <p class="x-fc--secondary hp-fs--sm">
                더할 사람의 이름과 사번을 정확히 입력하고 확인을 누르세요. 둘 다 맞는 사용자만
                찾습니다.
              </p>
              <div class="publish__member-lookup" data-testid="member-lookup">
                <x-text-field
                  v-model="memberName"
                  class="publish__member-input"
                  aria-label="이름"
                  placeholder="이름"
                  :maxlength="100"
                  @enter="lookupMember"
                />
                <x-text-field
                  v-model="memberEmployeeNo"
                  class="publish__member-input"
                  aria-label="사번"
                  placeholder="사번"
                  :maxlength="50"
                  @enter="lookupMember"
                />
                <x-button
                  id="member-lookup-button"
                  text="확인"
                  :disabled="!canLookupMember || memberLooking"
                  @click="lookupMember"
                />
              </div>
              <div
                v-if="memberLookup?.member"
                class="publish__member publish__member-found"
                data-testid="member-lookup-found"
              >
                <x-icon icon="user-01" size="sm" />
                <span class="publish__source-text">{{ memberLabel(memberLookup.member) }}</span>
                <x-button
                  :id="`member-${memberLookup.member.memberId}`"
                  size="small"
                  :icon="selectedMemberIds.has(memberLookup.member.memberId) ? 'check' : 'plus'"
                  :disabled="selectedMemberIds.has(memberLookup.member.memberId)"
                  @click="addMember(memberLookup.member)"
                >
                  <span class="sr-only">{{ memberLookup.member.name }}</span>
                  {{ selectedMemberIds.has(memberLookup.member.memberId) ? '더함' : '더하기' }}
                </x-button>
              </div>
              <p
                v-else-if="memberLookup"
                class="publish__member-missing x-fc--secondary hp-fs--sm"
                data-testid="member-lookup-missing"
                role="status"
              >
                이름과 사번이 모두 맞는 사용자를 찾지 못했습니다. 이름과 사번을 다시 확인해 주세요.
              </p>
              <div
                v-if="selectedMembers.length > 0"
                class="publish__chips"
                aria-label="고른 사용자"
                role="list"
              >
                <span v-for="member in selectedMembers" :key="member.memberId" role="listitem">
                  <x-chip
                    :text="memberLabel(member)"
                    leading-icon="user-01"
                    remove-button
                    :data-member-id="member.memberId"
                    @delete="removeMember(member.memberId)"
                  />
                </span>
              </div>
              <p v-if="membersError" class="x-helper-text x-helper-text--error">
                {{ membersError }}
              </p>
            </div>

            <p class="publish__notice hp-fs--sm">
              <x-icon icon="info-circle" size="sm" class="publish__notice-icon" />
              <span>
                공개 범위는 공개 주소에만 적용됩니다. 승인자·관리자와 담당 현업자는 공개 범위와
                상관없이 늘 열 수 있습니다.
              </span>
            </p>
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
.publish__scope-options {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm) var(--x-spacing-xl);
}
.publish__scope-target {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.publish__chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-xs);
}
.publish__member-lookup {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  gap: var(--x-spacing-xs);
}
.publish__member-input {
  flex: 1 1 160px;
  min-width: 0;
}
.publish__member {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-sm) var(--x-spacing-lg);
}
.publish__member-found {
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.publish__member-missing {
  padding: var(--x-spacing-xs) 0;
}
.publish__notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-badge-info-bg);
  color: var(--x-color-badge-info-fg);
}
.publish__notice-icon {
  flex: none;
  margin-top: var(--x-spacing-2xs);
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
