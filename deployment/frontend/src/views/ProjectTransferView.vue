<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { TriangleAlertIcon } from '@lucide/vue'
import type { AppCategory, ProjectDetail } from '@/api/project'
import { getProject, transferProject } from '@/api/project'
import type { Template } from '@/api/template'
import { listTemplates, templateAppType } from '@/api/template'
import { ApiError } from '@/api/http'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import { Button } from '@/components/ui/button'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import ProjectBasicFields from '@/components/project/ProjectBasicFields.vue'
import TemplatePicker from '@/components/project/TemplatePicker.vue'

const props = defineProps<{
  projectId: number
}>()

const router = useRouter()

const source = ref<ProjectDetail | null>(null)
const templates = ref<Template[]>([])
const notFound = ref(false)
const loadError = ref('')

const name = ref('')
const domain = ref('')
const description = ref('')
const category = ref<AppCategory>('DASHBOARD')
const domainOk = ref(false)
const templateId = ref<number | null>(null)

const submitting = ref(false)
const errorMessage = ref('')

/** 위치 표시. 왼쪽 메뉴처럼 앱 만들기에서 시작하고, 앱을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() => appSubpageBreadcrumbs(source.value))

const selectedTemplate = computed(
  () => templates.value.find((template) => template.templateId === templateId.value) ?? null,
)

const canSubmit = computed(
  () =>
    name.value.trim() !== '' &&
    domainOk.value &&
    selectedTemplate.value !== null &&
    templateAppType(selectedTemplate.value) !== null &&
    !submitting.value,
)

async function load() {
  try {
    const [project, loadedTemplates] = await Promise.all([
      getProject(props.projectId),
      listTemplates(),
    ])
    // 지금 값으로 채워 두고, 바꿀 것만 고치게 합니다.
    name.value = project.name
    domain.value = project.domain
    description.value = project.description ?? ''
    category.value = project.category
    templates.value = loadedTemplates
    source.value = project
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
  const template = selectedTemplate.value
  const type = template && templateAppType(template)
  if (!canSubmit.value || !template || !type) return
  errorMessage.value = ''
  submitting.value = true
  try {
    const project = await transferProject(props.projectId, {
      name: name.value.trim(),
      domain: domain.value,
      type,
      category: category.value,
      description: description.value.trim() || null,
      templateId: template.templateId,
    })
    await router.replace({ name: 'app-detail', params: { projectId: project.projectId } })
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '이관하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <template v-if="source">
    <PageHeader title="프로젝트 이관" :breadcrumbs="breadcrumbs">
      <template #description>
        <p class="text-caption text-muted-foreground">
          GitLab 저장소는 그대로 두고, 이름 · 서비스 주소 · 배포 방식을 새로 정한 프로젝트로
          옮깁니다.
        </p>
      </template>
    </PageHeader>

    <form
      class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]"
      @submit.prevent="submit"
    >
      <SectionCard title="새 프로젝트" body-class="gap-6">
        <ProjectBasicFields
          v-model:name="name"
          v-model:domain="domain"
          v-model:description="description"
          v-model:category="category"
          v-model:domain-ok="domainOk"
          :keep-domain="source.domain"
        />
      </SectionCard>

      <div class="flex flex-col gap-4">
        <SectionCard title="배포 방식">
          <p class="text-caption text-muted-foreground">
            저장소 내용은 바꾸지 않습니다. 고른 방식이 저장소의 gscode.yaml과 맞아야 확인용 배포를
            통과합니다.
          </p>
          <TemplatePicker
            v-model="templateId"
            :templates="templates"
            :category="category"
            :initial-template-id="source.template.templateId"
          />
        </SectionCard>

        <SectionCard title="이관하면">
          <ul class="flex flex-col gap-2">
            <li>
              저장소 {{ source.repoUrl }}와 그 주소는 그대로이고, 저장소 이름만 새 서비스 주소로
              바뀝니다.
            </li>
            <li>
              지금 프로젝트의 확인용 · 서비스 주소가 닫히고 실행 중인 앱이 지워집니다. 새
              프로젝트에서 확인용 배포와 공개 요청을 다시 합니다.
            </li>
            <li>사용 데이터 권한은 새 프로젝트의 공개 요청이 승인될 때 다시 받습니다.</li>
          </ul>
          <p
            v-if="source.status === 'OPERATING'"
            class="flex items-start gap-2 rounded-lg bg-warning-soft px-4 py-3 text-warning-soft-foreground"
          >
            <TriangleAlertIcon class="mt-1 size-4 shrink-0" aria-hidden="true" />
            지금 운영 중인 앱입니다. 새 프로젝트를 다시 공개할 때까지 사용자가 앱을 쓸 수 없습니다.
          </p>
          <p v-if="errorMessage" role="alert" class="text-caption text-danger">
            {{ errorMessage }}
          </p>
          <div class="flex justify-end border-t pt-4">
            <Button type="submit" size="lg" :disabled="!canSubmit">
              {{ submitting ? '이관하고 있습니다' : '이관' }}
            </Button>
          </div>
        </SectionCard>
      </div>
    </form>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="text-muted-foreground">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="프로젝트 이관" :breadcrumbs="breadcrumbs" />
    <p role="alert" class="text-danger">{{ loadError }}</p>
  </template>

  <LoadingRegion v-else label="앱을 불러오는 중">
    <SkeletonPageHeader />
    <div class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <SkeletonCard :lines="5" />
      <SkeletonCard :lines="3" />
    </div>
  </LoadingRegion>
</template>
