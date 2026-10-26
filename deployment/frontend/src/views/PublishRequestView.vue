<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ClockIcon, ExternalLinkIcon } from '@lucide/vue'
import type { DataSource } from '@/api/dataSource'
import { listDataSources } from '@/api/dataSource'
import type { ProjectDetail } from '@/api/project'
import { getProject } from '@/api/project'
import { imageVersion, requestRelease } from '@/api/publishRequest'
import { ApiError } from '@/api/http'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Textarea } from '@/components/ui/textarea'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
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
const dataSourceIds = ref<number[]>([])
const submitting = ref(false)
const changeLogInvalid = ref(false)
const errorMessage = ref('')

/** 이미 공개한 앱이면 업데이트입니다. 업데이트도 처음 공개와 같이 승인을 거칩니다. */
const isUpdate = computed(() => project.value?.deployImageName != null)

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

/** 위치 표시. 확인용 배포 화면처럼 대시보드에서 시작하고, 앱을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() => [
  { label: '대시보드', to: { name: 'dashboard' } },
  ...(project.value
    ? [
        {
          label: project.value.name,
          to: { name: 'app-detail', params: { projectId: props.projectId } },
        },
      ]
    : []),
])

const approvalNotice = computed(() => {
  const subject = isUpdate.value ? '운영 중인 앱의 업데이트도' : '처음 공개하는 앱은'
  return `${subject} 배포 승인을 거친 뒤 공개됩니다.`
})

function toggleDataSource(dataSourceId: number, checked: boolean | 'indeterminate') {
  dataSourceIds.value =
    checked === true
      ? [...dataSourceIds.value, dataSourceId]
      : dataSourceIds.value.filter((id) => id !== dataSourceId)
}

async function loadProject() {
  project.value = await getProject(props.projectId)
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
  }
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
      // 확인용 버전이 바뀌었으므로 새 버전을 보여 주고 다시 확인하게 합니다.
      await loadProject().catch(() => undefined)
    }
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <template v-if="project">
    <PageHeader title="공개 요청" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="text-caption text-muted-foreground">
          {{ project.name }} · 확인한 버전을 사내 사용자에게 공개하도록 요청합니다.
        </p>
      </template>
    </PageHeader>

    <div class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <SectionCard v-if="!project.developImageName" title="공개할 버전이 없습니다">
        <p>확인용 배포를 마친 버전만 공개를 요청할 수 있습니다. 확인용 배포를 먼저 해 주세요.</p>
        <Button as-child class="self-start">
          <RouterLink :to="{ name: 'dev-deploy', params: { projectId: project.projectId } }">
            확인용 배포하러 가기
          </RouterLink>
        </Button>
      </SectionCard>

      <SectionCard
        v-else-if="project.developImageName === project.deployImageName"
        title="이미 공개된 버전입니다"
      >
        <p>
          확인용 주소에 떠 있는 버전({{ imageVersion(project.developImageName) }})이 지금 공개된
          버전과 같습니다. 고친 뒤 확인용 배포를 먼저 해 주세요.
        </p>
        <Button as-child class="self-start">
          <RouterLink :to="{ name: 'dev-deploy', params: { projectId: project.projectId } }">
            확인용 배포하러 가기
          </RouterLink>
        </Button>
      </SectionCard>

      <SectionCard v-else body-class="gap-6">
        <div class="flex flex-col gap-2">
          <span class="font-bold">배포할 버전</span>
          <div class="flex flex-wrap items-center gap-x-3 gap-y-1">
            <span class="rounded-md bg-muted px-2 py-0.5 font-medium">
              {{ imageVersion(project.developImageName) }}
            </span>
            <span class="text-caption text-muted-foreground">
              지금 확인용 주소에 떠 있는 버전
              <template v-if="project.deployImageName">
                · 운영 중 {{ imageVersion(project.deployImageName) }}
              </template>
            </span>
          </div>
          <a
            :href="project.devServiceUrl"
            target="_blank"
            rel="noopener noreferrer"
            class="inline-flex items-center gap-1 self-start text-caption text-primary hover:underline"
          >
            {{ project.devServiceUrl }}
            <ExternalLinkIcon class="size-3.5" aria-hidden="true" />
          </a>
        </div>

        <div class="flex flex-col gap-2">
          <label for="change-log" class="font-bold">
            변경 내역
            <span class="text-caption font-normal text-muted-foreground">
              승인자가 심사할 때 읽습니다
            </span>
          </label>
          <Textarea
            id="change-log"
            v-model="changeLog"
            :maxlength="CHANGE_LOG_MAX_LENGTH"
            :aria-invalid="changeLogInvalid || undefined"
            placeholder="예: 지역·기간 필터 추가, 전년 동기 대비 증감률 열 추가"
            class="min-h-24 text-body"
          />
          <p class="self-end text-caption text-muted-foreground">
            {{ changeLog.length }} / {{ CHANGE_LOG_MAX_LENGTH }}
          </p>
        </div>

        <fieldset class="flex flex-col gap-2">
          <legend class="mb-1 font-bold">
            사용 데이터
            <span class="text-caption font-normal text-muted-foreground">
              앱에 등록한 데이터 소스가 골라져 있습니다
            </span>
          </legend>
          <p v-if="dataSources.length === 0" class="text-muted-foreground">
            고를 수 있는 데이터 소스가 없습니다.
          </p>
          <div
            v-for="source in dataSources"
            :key="source.dataSourceId"
            class="flex items-start gap-3"
          >
            <Checkbox
              :id="`data-source-${source.dataSourceId}`"
              :model-value="dataSourceIds.includes(source.dataSourceId)"
              class="mt-1"
              @update:model-value="toggleDataSource(source.dataSourceId, $event)"
            />
            <label :for="`data-source-${source.dataSourceId}`" class="min-w-0 cursor-pointer">
              <DataSourceSummary
                :data-source="source"
                :is-new="
                  dataSourceIds.includes(source.dataSourceId) &&
                  !grantedIds.has(source.dataSourceId)
                "
              />
            </label>
          </div>
        </fieldset>

        <dl class="grid grid-cols-[96px_minmax(0,1fr)] border-t pt-2">
          <!-- 공개 배포는 회사 계정으로 로그인한 사내 사용자 누구나 쓸 수 있습니다(기능 명세). -->
          <dt class="py-1.5 text-muted-foreground">인증</dt>
          <dd class="py-1.5">회사 계정(SSO)</dd>
          <dt class="py-1.5 text-muted-foreground">공개 범위</dt>
          <dd class="py-1.5">사내 전체</dd>
        </dl>

        <p v-if="errorMessage" role="alert" class="text-caption text-danger">
          {{ errorMessage }}
        </p>
        <div class="flex justify-end border-t pt-4">
          <Button size="lg" :disabled="submitting" @click="submit">요청 보내기</Button>
        </div>
      </SectionCard>

      <SectionCard title="승인">
        <p
          class="flex items-start gap-2 rounded-lg bg-warning-soft px-4 py-3 text-warning-soft-foreground"
        >
          <ClockIcon class="mt-1 size-4 shrink-0" aria-hidden="true" />
          <span>
            {{ approvalNotice }}
            <template v-if="newDataSourceCount > 0">
              새로 쓰는 데이터 {{ newDataSourceCount }}개는 승인되면 읽기 권한이 생깁니다.
            </template>
          </span>
        </p>
        <ol class="flex flex-col gap-3" aria-label="진행 단계">
          <li
            v-for="(step, index) in ['요청', '배포 승인', '공개']"
            :key="step"
            class="flex items-center gap-3"
          >
            <span
              :class="
                cn(
                  'size-2.5 shrink-0 rounded-full',
                  index === 0 ? 'bg-primary' : 'border border-muted-foreground',
                )
              "
              aria-hidden="true"
            />
            <span :class="cn(index === 0 && 'font-bold')">{{ step }}</span>
            <span v-if="index === 2" class="truncate text-caption text-muted-foreground">
              {{ project.serviceUrl }}
            </span>
          </li>
        </ol>
      </SectionCard>
    </div>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="text-muted-foreground">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="공개 요청" :breadcrumbs="breadcrumbs" />
    <p role="alert" class="text-danger">{{ loadError }}</p>
  </template>
</template>
