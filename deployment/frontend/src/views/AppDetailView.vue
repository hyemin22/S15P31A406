<script setup lang="ts">
import { computed, inject, onMounted, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ArrowRightLeftIcon, ExternalLinkIcon, PencilIcon, Trash2Icon } from '@lucide/vue'
import type { ProjectDetail } from '@/api/project'
import { APP_CATEGORY_LABELS, getProject } from '@/api/project'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import { Button } from '@/components/ui/button'
import ExternalLink from '@/components/common/ExternalLink.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import AppStageBadge, { stageOfStatus } from '@/components/project/AppStageBadge.vue'
import ProjectDeleteDialog from '@/components/project/ProjectDeleteDialog.vue'
import ProjectEditDialog from '@/components/project/ProjectEditDialog.vue'
import { APP_OWNER_VIEW_KEY } from '@/components/layout/appOwnerView'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '앱 스토어', to: { name: 'app-store' } }]

const router = useRouter()
const { info } = getSession()
const project = ref<ProjectDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')

/** 담당 현업자에게만 저장소 연결·배포 버튼을 보여 줍니다. 실제 권한은 API가 다시 확인합니다. */
const isOwner = computed(
  () => project.value !== null && info.value?.memberId === String(project.value.owner.memberId),
)
/** 이름·설명 수정(PROJ-05)과 삭제(PROJ-09)는 담당 현업자와 관리자가 합니다. */
const canEdit = computed(() => isOwner.value || info.value?.roles.includes('ADMIN') === true)
const editOpen = ref(false)
const deleteOpen = ref(false)
const isOperating = computed(() => project.value?.status === 'OPERATING')

// 왼쪽 메뉴에 제작자인지 알려 줍니다. 받기 전에는 null, 못 받으면 앱 스토어로 둡니다.
const setOwnerView = inject(APP_OWNER_VIEW_KEY, null)
watch(
  () => (project.value ? isOwner.value : notFound.value || loadError.value ? false : null),
  (owner) => setOwnerView?.(owner),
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

/** 삭제하면 이 주소는 더 이상 없으므로 대시보드로 돌아갑니다. */
async function onDeleted() {
  await router.replace({ name: 'dashboard' })
}

onMounted(load)
</script>

<template>
  <template v-if="project">
    <PageHeader :title="project.name" :breadcrumbs="BREADCRUMBS">
      <template #description>
        <div class="flex flex-wrap items-center gap-2">
          <AppStageBadge
            :stage="stageOfStatus(project.status)"
            :dev-deployed="project.developImageName !== null"
          />
          <span class="text-caption text-muted-foreground">
            {{ APP_CATEGORY_LABELS[project.category] }}
          </span>
        </div>
      </template>
      <template #actions>
        <div class="flex items-center gap-2">
          <Button v-if="canEdit" variant="outline" size="lg" @click="editOpen = true">
            <PencilIcon aria-hidden="true" />수정
          </Button>
          <Button v-if="isOperating" as-child size="lg">
            <a :href="project.serviceUrl" target="_blank" rel="noopener noreferrer">
              서비스 접속<ExternalLinkIcon aria-hidden="true" />
            </a>
          </Button>
          <Button v-else size="lg" disabled>아직 공개 전입니다</Button>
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

    <div class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <SectionCard title="소개">
        <p class="whitespace-pre-line">{{ project.description || '설명이 없습니다.' }}</p>
      </SectionCard>

      <div class="flex flex-col gap-4">
        <SectionCard title="정보">
          <dl class="grid grid-cols-[96px_minmax(0,1fr)] gap-y-2">
            <dt class="text-muted-foreground">담당 현업자</dt>
            <dd>{{ project.owner.name }}</dd>
            <dt class="text-muted-foreground">서비스 주소</dt>
            <dd class="break-all">
              <ExternalLink :href="project.serviceUrl" />
            </dd>
            <dt class="text-muted-foreground">공개 범위</dt>
            <dd>사내 전체</dd>
            <dt class="text-muted-foreground">사용 데이터</dt>
            <dd>
              <template v-if="project.dataSources.length">
                {{ project.dataSources.map((source) => source.displayName).join(', ') }}
              </template>
              <span v-else class="text-muted-foreground">없음</span>
            </dd>
          </dl>
        </SectionCard>

        <SectionCard v-if="isOwner" title="내 앱 관리">
          <dl class="grid grid-cols-[96px_minmax(0,1fr)] gap-y-2">
            <dt class="text-muted-foreground">확인용 주소</dt>
            <dd class="break-all">
              <ExternalLink :href="project.devServiceUrl" />
            </dd>
            <dt class="text-muted-foreground">저장소</dt>
            <dd class="break-all">
              <ExternalLink :href="project.repoWebUrl">{{
                project.repoUrl ?? '연결 전'
              }}</ExternalLink>
            </dd>
          </dl>
          <div class="flex flex-wrap gap-2 border-t pt-4">
            <Button v-if="!project.repoUrl" as-child>
              <RouterLink :to="{ name: 'project-repository', params: { projectId } }">
                저장소 연결
              </RouterLink>
            </Button>
            <template v-else>
              <Button as-child variant="outline">
                <RouterLink :to="{ name: 'dev-deploy', params: { projectId } }">
                  확인용 배포
                </RouterLink>
              </Button>
              <Button
                v-if="
                  project.developImageName && project.developImageName !== project.deployImageName
                "
                as-child
              >
                <RouterLink :to="{ name: 'publish-request', params: { projectId } }">
                  공개 요청
                </RouterLink>
              </Button>
            </template>
          </div>
        </SectionCard>

        <SectionCard v-if="canEdit" title="이관 · 삭제">
          <p class="text-muted-foreground">
            이관은 GitLab 저장소만 그대로 두고 새 이름 · 서비스 주소 · 배포 방식의 프로젝트로
            옮깁니다. 삭제는 실행 중인 앱, 화면 파일, 저장소까지 지우며 되돌릴 수 없습니다.
          </p>
          <div class="flex justify-end gap-2 border-t pt-4">
            <Button v-if="project.repoUrl" as-child variant="outline">
              <RouterLink :to="{ name: 'project-transfer', params: { projectId } }">
                <ArrowRightLeftIcon aria-hidden="true" />이관
              </RouterLink>
            </Button>
            <Button variant="destructive" @click="deleteOpen = true">
              <Trash2Icon aria-hidden="true" />삭제
            </Button>
          </div>
        </SectionCard>
      </div>
    </div>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="BREADCRUMBS" />
    <p class="text-muted-foreground">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="앱 상세" :breadcrumbs="BREADCRUMBS" />
    <p role="alert" class="text-danger">{{ loadError }}</p>
  </template>
</template>
