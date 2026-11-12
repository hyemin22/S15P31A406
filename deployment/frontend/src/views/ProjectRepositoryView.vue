<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import type { ProjectDetail } from '@/api/project'
import { forkRepository, getProject } from '@/api/project'
import { ApiError } from '@/api/http'
import { appSubpageBreadcrumbs } from '@/lib/breadcrumbs'
import { clientName, projectLaunchUrl, type LauncherClient } from '@/lib/launcher'
import { downloadInstaller } from '@/api/plugin'
import PageHeader from '@/components/common/PageHeader.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import AiClientSelector from '@/components/project/AiClientSelector.vue'
import CreateSteps from '@/components/project/CreateSteps.vue'
import ReadinessCheck from '@/components/project/ReadinessCheck.vue'

const props = defineProps<{
  projectId: number
}>()

const route = useRoute()
const client = ref<LauncherClient>(route.query.client === 'claude' ? 'claude' : 'codex')
const toolName = computed(() => clientName(client.value))
const identityConnected = ref(false)
watch(client, () => {
  launchRequested.value = false
  identityConnected.value = false
})

const project = ref<ProjectDetail | null>(null)
const notFound = ref(false)
const loadError = ref('')
const forking = ref(false)
const errorMessage = ref('')
const copied = ref(false)
const launchRequested = ref(false)
const downloadingStarter = ref(false)
const downloadedInstaller = ref('')
const starterError = ref('')

async function download() {
  if (downloadingStarter.value) return
  downloadingStarter.value = true
  starterError.value = ''
  try {
    downloadedInstaller.value = await downloadInstaller()
  } catch (error) {
    starterError.value = messageOf(error, '설치 파일을 받지 못했어요. 다시 시도해 주세요.')
  } finally {
    downloadingStarter.value = false
  }
}

/** 위치 표시. 확인용 배포 화면처럼 앱 만들기에서 시작하고, 앱을 받은 뒤 앱 이름을 잇습니다. */
const breadcrumbs = computed(() => appSubpageBreadcrumbs(project.value))

const hasRepository = computed(() => project.value?.repoUrl != null)

// 화면 명세(PRJ-02b)의 시작 프롬프트: 클론 → AGENTS.md·get_rules로 규칙 확인 → 시안 확인 → 구현 → 커밋 전 검사
const startPrompt = computed(() => {
  const target = project.value?.repoCloneUrl ?? `GitLab의 ${project.value?.repoUrl ?? ''}`
  return (
    `${target} 저장소를 클론하고 저장소 루트의 AGENTS.md를 먼저 읽어 줘. ` +
    '코드를 고치기 전에 get_rules로 회사 규칙을 확인하고, ' +
    `「${project.value?.name ?? ''}」 앱의 디자인·레이아웃 시안을 먼저 보여 줘. ` +
    '내 확인을 받은 뒤 구현하고, README.md의 「커밋 전에」 검사를 통과시켜 줘.'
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
  <div class="repository">
    <template v-if="project">
      <PageHeader
        :title="hasRepository ? `${toolName}로 시작` : '저장소 생성'"
        :breadcrumbs="breadcrumbs"
      >
        <template #description>
          <CreateSteps :current="hasRepository ? 2 : 1" class="repository__steps" />
        </template>
      </PageHeader>

      <div class="repository__columns">
        <template v-if="hasRepository">
          <x-page-contents>
            <x-box :title="`${toolName}에서 개발 이어가기`" contents-gap="medium">
              <AiClientSelector v-model="client" />
              <ReadinessCheck
                :client="client"
                @identity-connection="identityConnected = $event === 'connected'"
              />
              <p>
                GitLab 초대를 수락했다면 아래 버튼을 눌러 주세요. {{ toolName }} 데스크톱 앱에서
                준비된 문구를 전송하면 앱 정보를 확인하고 저장소를 내려받은 뒤 해당 폴더를 열어
                줘요.
              </p>
              <x-button
                class="hp-fit"
                shape="solid"
                color="primary"
                icon="stars-01"
                :href="projectLaunchUrl(projectId, client)"
                :disabled="!identityConnected"
                :text="`${toolName}에서 개발 이어가기`"
                @click="launchRequested = identityConnected"
              />
              <p v-if="!identityConnected" class="x-fc--secondary hp-fs--sm">
                설치 여부 확인에서 Git 작성자 연결을 완료한 뒤 개발을 이어가 주세요.
              </p>
              <p v-if="launchRequested" role="status" class="x-fc--secondary hp-fs--sm">
                도우미 실행을 요청했어요. 열기 확인이 나오면 허용해 주세요. 아직 저장소 다운로드가
                끝났다는 뜻은 아니에요.
              </p>
              <details class="repository__details hp-fs--sm">
                <summary class="repository__summary hp-fw--medium">도우미가 열리지 않나요?</summary>
                <div class="repository__details-body">
                  <p>
                    GSCode 설치 프로그램에서 필요한 프로그램을 설치한 뒤 다시 눌러 주세요.
                    Codex·Claude와 Docker는 설치 과정에서 선택할 수 있어요.
                  </p>
                  <x-button
                    class="hp-fit"
                    icon="download-02"
                    :disabled="downloadingStarter"
                    :text="downloadingStarter ? '파일 준비 중' : 'GSCode 설치 프로그램 다운로드'"
                    @click="download"
                  />
                  <p v-if="downloadedInstaller" role="status">
                    다운로드가 완료되면 GSCode 설치 파일을 실행해 주세요.
                  </p>
                  <p v-if="starterError" role="alert" class="x-fc--error">{{ starterError }}</p>
                </div>
              </details>
              <details class="repository__details">
                <summary class="repository__summary hp-fw--medium">
                  직접 실행할 때 사용할 문구
                </summary>
                <div class="repository__details-body">
                  <p>
                    저장소가 준비되었습니다. 회사 메일로 온 GitLab 초대를 수락한 뒤, 아래 내용을
                    {{ toolName }}에 한 번에 붙여 넣으면 클론부터 로컬 검사까지 진행합니다.
                  </p>
                  <div class="repository__prompt">
                    <div class="repository__prompt-head">
                      <span class="repository__icon-title x-fc--secondary hp-fs--sm">
                        <x-icon icon="stars-01" size="xs" />시작 프롬프트
                      </span>
                      <x-button
                        size="small"
                        icon="copy-01"
                        :text="copied ? '복사했습니다' : '복사'"
                        @click="copyPrompt"
                      />
                    </div>
                    <p>{{ startPrompt }}</p>
                  </div>
                </div>
              </details>
              <details class="repository__details">
                <summary class="repository__summary hp-fw--medium">개발자용 상세</summary>
                <dl class="repository__info hp-fs--sm">
                  <dt>저장소</dt>
                  <dd class="hp-break">
                    <a
                      v-if="project.repoWebUrl"
                      :href="project.repoWebUrl"
                      target="_blank"
                      rel="noopener noreferrer"
                      class="repository__link"
                    >
                      {{ project.repoUrl }}<x-icon icon="link-external-01" size="xs" />
                    </a>
                    <template v-else>{{ project.repoUrl }}</template>
                  </dd>
                  <template v-if="project.repoCloneUrl">
                    <dt>클론</dt>
                    <dd>
                      <code class="repository__code">git clone {{ project.repoCloneUrl }}</code>
                    </dd>
                  </template>
                  <dt>권한</dt>
                  <dd>Developer (기본 브랜치에 push·merge 가능, 저장소 삭제는 플랫폼에서만)</dd>
                </dl>
              </details>
            </x-box>
          </x-page-contents>

          <x-page-contents>
            <x-box title="다음 할 일" contents-gap="medium">
              <ol class="repository__todo">
                <li>{{ toolName }}로 구현하고 로컬 검사를 통과합니다.</li>
                <li>확인용 배포로 {{ project.devServiceUrl }}에서 직접 써 봅니다.</li>
                <li>공개 요청을 보내고 승인되면 모든 직원이 씁니다.</li>
              </ol>
              <!-- 앱 관리(PRJ-03) 화면이 생기기 전까지 프로젝트 페이지는 앱 상세(STORE-02)입니다. -->
              <x-footer>
                <x-button
                  shape="solid"
                  color="primary"
                  text="프로젝트로 이동"
                  :to="{ name: 'app-detail', params: { projectId } }"
                />
              </x-footer>
            </x-box>
          </x-page-contents>
        </template>

        <x-page-contents v-else>
          <x-box title="표준 템플릿으로 저장소 만들기" contents-gap="medium">
            <p>
              「{{ project.template.name }}」 템플릿을 복사해 이 앱의 GitLab 저장소를 만들고, 회사
              메일로 Developer 권한 초대를 보냅니다.
            </p>
            <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
              {{ errorMessage }}
            </p>
            <x-footer>
              <x-button
                shape="solid"
                color="primary"
                icon="branch"
                :disabled="forking"
                :text="forking ? '만들고 있습니다' : '저장소 만들기'"
                @click="fork"
              />
            </x-footer>
          </x-box>
        </x-page-contents>
      </div>
    </template>

    <template v-else-if="notFound">
      <PageHeader title="앱을 찾을 수 없습니다" :breadcrumbs="breadcrumbs" />
      <p class="x-fc--secondary">삭제되었거나 잘못된 주소입니다.</p>
    </template>

    <template v-else-if="loadError">
      <PageHeader title="저장소 생성" :breadcrumbs="breadcrumbs" />
      <p role="alert" class="x-fc--error">{{ loadError }}</p>
    </template>

    <LoadingRegion v-else label="앱을 불러오는 중">
      <SkeletonPageHeader />
      <div class="repository__columns">
        <SkeletonCard :lines="4" />
        <SkeletonCard :lines="3" />
      </div>
    </LoadingRegion>
  </div>
</template>

<style scoped>
.repository {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}
.repository__steps {
  margin-top: var(--x-spacing-sm);
}
.repository__columns {
  display: grid;
  align-items: start;
  gap: var(--x-spacing-lg);
}
.repository__details {
  padding: var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.repository__summary {
  cursor: pointer;
}
.repository__details-body {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  margin-top: var(--x-spacing-md);
}
.repository__prompt {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.repository__prompt-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.repository__icon-title,
.repository__link {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.repository__link {
  color: var(--x-color-fg-primary);
}
.repository__link:hover {
  text-decoration: underline;
}
.repository__info {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  row-gap: var(--x-spacing-sm);
  margin-top: var(--x-spacing-md);
}
.repository__info dt {
  color: var(--x-color-fg-secondary);
}
.repository__code {
  display: block;
  padding: var(--x-spacing-xs) var(--x-spacing-sm);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-tertiary);
  overflow-wrap: anywhere;
}
.repository__todo {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding-left: var(--x-spacing-lg-xl);
  list-style: decimal;
}

@media (min-width: 1024px) {
  .repository__columns {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  }
}
</style>
