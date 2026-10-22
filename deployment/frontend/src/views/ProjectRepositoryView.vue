<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { CopyIcon, ExternalLinkIcon, GitForkIcon, SparklesIcon } from '@lucide/vue'
import type { ProjectDetail } from '@/api/project'
import { forkRepository, getProject } from '@/api/project'
import { ApiError } from '@/api/http'
import { Button } from '@/components/ui/button'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import CreateSteps from '@/components/project/CreateSteps.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '대시보드', to: { name: 'dashboard' } }]

const project = ref<ProjectDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')
const forking = ref(false)
const errorMessage = ref('')
const copied = ref(false)

const hasRepository = computed(() => project.value?.repoUrl != null)

// 화면 명세(PRJ-02b)의 시작 프롬프트: 클론 → 규칙 확인 → 구현 초안 → 로컬 검사
const startPrompt = computed(() => {
  const target = project.value?.repoCloneUrl ?? `GitLab의 ${project.value?.repoUrl ?? ''}`
  return (
    `${target} 저장소를 클론하고 AGENTS.md의 규칙을 먼저 읽어 줘. ` +
    `그다음 「${project.value?.name ?? ''}」 앱의 첫 화면 초안을 만들어 주고, ` +
    'npm run gscode:check로 로컬 검사를 통과시켜 줘. 고치기 전에 계획을 먼저 보여 줘.'
  )
})

function messageOf(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

async function load() {
  try {
    project.value = await getProject(props.projectId)
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      notFound.value = true
    } else {
      loadError.value = messageOf(error, '앱을 불러오지 못했습니다. 다시 시도해 주세요.')
    }
  }
}

/** 저장소를 함께 만들기 전에 등록한 프로젝트만 여기서 저장소를 만듭니다. */
async function fork() {
  if (forking.value || !project.value) return
  errorMessage.value = ''
  forking.value = true
  try {
    const repository = await forkRepository(props.projectId)
    project.value = {
      ...project.value,
      repoUrl: repository.repoUrl,
      repoWebUrl: repository.webUrl,
      repoCloneUrl: repository.httpCloneUrl,
    }
  } catch (error) {
    errorMessage.value = messageOf(error, '저장소를 만들지 못했습니다. 다시 시도해 주세요.')
  } finally {
    forking.value = false
  }
}

async function copyPrompt() {
  await navigator.clipboard.writeText(startPrompt.value)
  copied.value = true
}

onMounted(load)
</script>

<template>
  <template v-if="project">
    <PageHeader :title="hasRepository ? 'Codex로 시작' : '저장소 생성'" :breadcrumbs="BREADCRUMBS">
      <template #description>
        <CreateSteps :current="hasRepository ? 2 : 1" class="mt-2" />
      </template>
    </PageHeader>

    <div class="grid items-start gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <template v-if="hasRepository">
        <SectionCard title="Codex에 입력">
          <p>
            저장소가 준비되었습니다. 회사 메일로 온 GitLab 초대를 수락한 뒤, 아래 내용을 Codex에 한
            번에 붙여 넣으면 클론부터 로컬 검사까지 진행합니다.
          </p>
          <div class="flex flex-col gap-2 rounded-lg bg-muted p-4">
            <div class="flex items-center justify-between gap-2">
              <span class="flex items-center gap-1 text-caption text-muted-foreground">
                <SparklesIcon class="size-3.5" aria-hidden="true" />시작 프롬프트
              </span>
              <Button variant="outline" size="sm" @click="copyPrompt">
                <CopyIcon aria-hidden="true" />
                {{ copied ? '복사했습니다' : '복사' }}
              </Button>
            </div>
            <p>{{ startPrompt }}</p>
          </div>
          <details class="rounded-lg border px-4 py-3">
            <summary class="cursor-pointer font-medium">개발자용 상세</summary>
            <dl class="mt-3 grid grid-cols-[96px_minmax(0,1fr)] gap-y-2 text-caption">
              <dt class="text-muted-foreground">저장소</dt>
              <dd class="break-all">
                <a
                  v-if="project.repoWebUrl"
                  :href="project.repoWebUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="inline-flex items-center gap-1 text-primary hover:underline"
                >
                  {{ project.repoUrl }}<ExternalLinkIcon class="size-3.5" aria-hidden="true" />
                </a>
                <template v-else>{{ project.repoUrl }}</template>
              </dd>
              <template v-if="project.repoCloneUrl">
                <dt class="text-muted-foreground">클론</dt>
                <dd>
                  <code class="block rounded bg-code px-2 py-1 break-all text-code-foreground">
                    git clone {{ project.repoCloneUrl }}
                  </code>
                </dd>
              </template>
              <dt class="text-muted-foreground">권한</dt>
              <dd>Developer (기본 브랜치에 push·merge 가능, 저장소 삭제는 플랫폼에서만)</dd>
            </dl>
          </details>
        </SectionCard>

        <SectionCard title="다음 할 일">
          <ol class="flex list-decimal flex-col gap-2 pl-5">
            <li>Codex로 구현하고 로컬 검사를 통과합니다.</li>
            <li>확인용 배포로 {{ project.devServiceUrl }}에서 직접 써 봅니다.</li>
            <li>공개 요청을 보내고 승인되면 모든 직원이 씁니다.</li>
          </ol>
          <!-- 앱 관리(PRJ-03) 화면이 생기기 전까지 프로젝트 페이지는 앱 상세(STORE-02)입니다. -->
          <div class="flex justify-end border-t pt-4">
            <Button as-child>
              <RouterLink :to="{ name: 'app-detail', params: { projectId } }">
                프로젝트로 이동
              </RouterLink>
            </Button>
          </div>
        </SectionCard>
      </template>

      <SectionCard v-else title="표준 템플릿으로 저장소 만들기">
        <p>
          「{{ project.template.name }}」 템플릿을 복사해 이 앱의 GitLab 저장소를 만들고, 회사
          메일로 Developer 권한 초대를 보냅니다.
        </p>
        <p v-if="errorMessage" role="alert" class="text-caption text-danger">
          {{ errorMessage }}
        </p>
        <div class="flex justify-end border-t pt-4">
          <Button size="lg" :disabled="forking" @click="fork">
            <GitForkIcon aria-hidden="true" />
            {{ forking ? '만들고 있습니다' : '저장소 만들기' }}
          </Button>
        </div>
      </SectionCard>
    </div>
  </template>

  <template v-else-if="notFound">
    <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="BREADCRUMBS" />
    <p class="text-muted-foreground">삭제되었거나 잘못된 주소입니다.</p>
  </template>

  <template v-else-if="loadError">
    <PageHeader title="저장소 생성" :breadcrumbs="BREADCRUMBS" />
    <p role="alert" class="text-danger">{{ loadError }}</p>
  </template>
</template>
