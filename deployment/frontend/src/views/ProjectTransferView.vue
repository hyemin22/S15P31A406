<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { AppCategory, ProjectDetail } from '@/api/project'
import { getProject, transferProject } from '@/api/project'
import type { Template } from '@/api/template'
import { listTemplates, templateAppType } from '@/api/template'
import { ApiError } from '@/api/http'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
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
        <p class="transfer__caption">
          GitLab 저장소는 그대로 두고, 이름 · 서비스 주소 · 배포 방식을 새로 정한 프로젝트로
          옮깁니다.
        </p>
      </template>
    </PageHeader>

    <form class="transfer__grid" @submit.prevent="submit">
      <SectionCard title="새 프로젝트">
        <ProjectBasicFields
          v-model:name="name"
          v-model:domain="domain"
          v-model:description="description"
          v-model:category="category"
          v-model:domain-ok="domainOk"
          :keep-domain="source.domain"
        />
      </SectionCard>

      <div class="transfer__column">
        <SectionCard title="배포 방식">
          <p class="transfer__caption">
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
          <ul class="transfer__list">
            <li>
              저장소 {{ source.repoUrl }}와 그 주소는 그대로이고, 저장소 이름만 새 서비스 주소로
              바뀝니다.
            </li>
            <li>
              지금 프로젝트의 확인용 · 서비스 주소가 닫히고 실행 중인 앱이 지워집니다. 새
              프로젝트에서 확인용 배포와 공개 요청을 다시 합니다.
            </li>
            <li>사용 데이터 권한은 새 프로젝트의 공개 요청이 승인될 때 다시 받습니다.</li>
            <li>
              앱 DB에 저장한 데이터와 중단 백업은 새 프로젝트로 옮기지 않고 함께 지워지며 되돌릴 수
              없습니다.
            </li>
          </ul>
          <p v-if="source.status === 'OPERATING'" class="transfer__warning">
            <x-icon icon="alert-triangle" class="transfer__warning-icon" />
            지금 운영 중인 앱입니다. 새 프로젝트를 다시 공개할 때까지 사용자가 앱을 쓸 수 없습니다.
          </p>
          <p v-if="errorMessage" role="alert" class="transfer__error">
            {{ errorMessage }}
          </p>
          <x-box auto-layout="row" justify="end" class="transfer__footer">
            <x-button
              type="submit"
              shape="solid"
              color="primary"
              :text="submitting ? '이관하고 있습니다' : '이관'"
              :disabled="!canSubmit"
            />
          </x-box>
        </SectionCard>
      </div>
    </form>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
    <p class="transfer__caption">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="프로젝트 이관" :breadcrumbs="breadcrumbs" />
    <p role="alert" class="transfer__error">{{ loadError }}</p>
  </template>

  <LoadingRegion v-else label="앱을 불러오는 중">
    <SkeletonPageHeader />
    <div class="transfer__grid">
      <SkeletonCard :lines="5" />
      <SkeletonCard :lines="3" />
    </div>
  </LoadingRegion>
</template>

<style scoped>
.transfer__caption {
  color: var(--x-color-fg-secondary);
}
.transfer__grid {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-md);
}
@media (min-width: 1024px) {
  .transfer__grid {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  }
}
.transfer__column {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-width: 0;
}
.transfer__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding-left: var(--x-spacing-lg);
  list-style: disc;
}
.transfer__warning {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-badge-warning-bg);
  color: var(--x-color-badge-warning-fg);
}
.transfer__warning-icon {
  margin-top: var(--x-spacing-2xs);
}
.transfer__error {
  color: var(--x-color-fg-error);
}
.transfer__footer {
  padding-top: var(--x-spacing-md);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
</style>
