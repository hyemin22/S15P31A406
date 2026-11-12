<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { downloadInstaller } from '@/api/plugin'
import { clientName, planLaunchUrl, type LauncherClient } from '@/lib/launcher'
import ManualPluginGuideDialog from './ManualPluginGuideDialog.vue'
import AiClientSelector from './AiClientSelector.vue'
import ReadinessCheck from './ReadinessCheck.vue'
import { readinessPort } from '@/lib/readiness'
import {
  launchProgressLabels,
  listenForLaunchProgress,
  type LaunchState,
} from '@/lib/launchProgress'

const open = defineModel<boolean>('open', { required: true })
const appIdea = ref('')
const requestId = ref(crypto.randomUUID())
const requested = ref(false)
const preparing = ref(false)
const progress = ref<LaunchState | null>(null)
const progressError = ref('')
const progressPort = ref(readinessPort())
const supportsProgress = ref(false)
const identityConnected = ref(false)
const legacyRequested = ref(false)
let stopProgress: (() => void) | undefined
function stopWatchingProgress() {
  stopProgress?.()
  stopProgress = undefined
  preparing.value = false
}
function startPlanning(event: MouseEvent, resume = false) {
  if (!resume && !identityConnected.value) {
    event.preventDefault()
    return
  }
  if (preparing.value) {
    event.preventDefault()
    return
  }
  stopWatchingProgress()
  progress.value = null
  progressError.value = ''
  legacyRequested.value = !supportsProgress.value
  if (legacyRequested.value) {
    requested.value = true
    return
  }
  try {
    stopProgress = listenForLaunchProgress(
      requestId.value,
      client.value,
      progressPort.value,
      (state) => {
        progress.value = state
        if (['requested', 'failed', 'startFailed', 'busy', 'cancelled'].includes(state)) {
          stopWatchingProgress()
          progressPort.value = readinessPort()
        }
      },
      () => {
        stopWatchingProgress()
        progressPort.value = readinessPort()
        progressError.value =
          '상태 확인 시간이 지났어요. 이미 앱이 열렸는지 먼저 확인해 주세요. 열리지 않았다면 도우미를 최신 설치 파일로 갱신하고 다시 시도해 주세요.'
      },
      resume,
    )
    preparing.value = true
    requested.value = true
  } catch {
    event.preventDefault()
    stopWatchingProgress()
    progressError.value = '진행 상태 확인을 시작하지 못했어요. 다시 시도해 주세요.'
  }
}
onBeforeUnmount(stopWatchingProgress)
const downloading = ref(false)
const downloadedFile = ref('')
let downloadAttempt = 0
const errorMessage = ref('')
const manualOpen = ref(false)
const client = ref<LauncherClient>('codex')
const toolName = computed(() => clientName(client.value))
const launchUrl = computed(() => {
  try {
    return planLaunchUrl(
      appIdea.value,
      requestId.value,
      false,
      client.value,
      supportsProgress.value ? progressPort.value : undefined,
    )
  } catch {
    return ''
  }
})

watch([appIdea, client], () => {
  stopWatchingProgress()
  progress.value = null
  progressError.value = ''
  progressPort.value = readinessPort()
  requestId.value = crypto.randomUUID()
  requested.value = false
  legacyRequested.value = false
})
watch(client, () => {
  supportsProgress.value = false
  identityConnected.value = false
})
watch(open, (value) => {
  identityConnected.value = false
  if (value) errorMessage.value = ''
})
const storageKey = 'gscode.active-planning.v1'
let restoring = false
function savePlanning() {
  if (restoring) return
  try {
    sessionStorage.setItem(
      storageKey,
      JSON.stringify({
        idea: appIdea.value,
        client: client.value,
        requestId: requestId.value,
        port: progressPort.value,
        preparing: preparing.value,
        requested: requested.value,
        progress: progress.value,
        supportsProgress: supportsProgress.value,
        error: progressError.value,
        savedAt: Date.now(),
      }),
    )
  } catch {
    /* 저장이 제한되면 현재 화면에서 진행한다. */
  }
}
watch(
  [appIdea, client, preparing, requested, progress, progressError, supportsProgress],
  savePlanning,
)
onMounted(async () => {
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey) || 'null')
    if (
      !saved ||
      !Number.isFinite(saved.savedAt) ||
      saved.savedAt > Date.now() + 5000 ||
      Date.now() - saved.savedAt > 600000 ||
      typeof saved.idea !== 'string'
    )
      return
    planLaunchUrl(saved.idea, saved.requestId, false, saved.client, saved.port)
    restoring = true
    appIdea.value = saved.idea
    client.value = saved.client
    await Promise.resolve()
    requestId.value = saved.requestId
    progressPort.value = saved.port
    supportsProgress.value = saved.supportsProgress === true
    requested.value = saved.requested === true
    progressError.value = typeof saved.error === 'string' ? saved.error : ''
    progress.value = saved.progress in launchProgressLabels ? saved.progress : null
    if (saved.preparing) startPlanning(new MouseEvent('click'), true)
  } catch {
    /* 잘못된 복원 정보로 실행하지 않는다. */
  } finally {
    restoring = false
  }
})
async function cancelPlanning() {
  try {
    const response = await fetch(
      `http://127.0.0.1:${progressPort.value}/check/${requestId.value}/cancel`,
      {
        method: 'POST',
        credentials: 'omit',
        redirect: 'error',
      },
    )
    if (!response.ok) throw new Error('cancel failed')
    // 종료 결과는 진행 상태 조회에서 확인한다.
  } catch {
    progressError.value = '취소를 확인하지 못했어요. 도우미의 진행 상태를 확인해 주세요.'
  }
}

async function download() {
  if (downloading.value) return
  errorMessage.value = ''
  downloadedFile.value = ''
  downloading.value = true
  const attempt = ++downloadAttempt
  try {
    downloadedFile.value = await downloadInstaller((message) => {
      if (attempt !== downloadAttempt) return
      downloadedFile.value = ''
      errorMessage.value = message
    })
  } catch (error) {
    errorMessage.value =
      error instanceof Error
        ? error.message
        : '설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.'
  } finally {
    downloading.value = false
  }
}
</script>

<template>
  <x-modal v-model:open="open" title="어떤 앱을 만들고 싶으세요?">
    <details class="new-app__panel" open>
      <summary class="new-app__summary hp-fw--bold">
        1. GSCode 설치하기
        <x-icon class="new-app__chevron" icon="chevron-down" size="sm" />
      </summary>
      <x-box contents-gap="medium" class="new-app__details">
        <p class="x-fc--secondary hp-fs--sm">
          처음 한 번 설치해 주세요. 설치 프로그램이 WSL2, Docker Desktop, Git을 준비하고 선택한
          Codex·Claude를 설치해요. WSL2 준비 중 Windows 재시작이 필요할 수 있어요.
        </p>
        <x-button
          class="hp-fit"
          :icon="downloading ? 'loading-01' : 'download-02'"
          :disabled="downloading"
          :text="downloading ? '파일 준비 중' : 'GSCode 설치 프로그램 다운로드'"
          @click="download"
        />
        <p v-if="downloadedFile" role="status" class="hp-fs--sm">
          다운로드가 완료되면 GSCode 설치 파일을 실행해 주세요. 설치를 마친 뒤 아래에서 설치 여부를
          확인해 주세요.
        </p>
        <p v-else class="x-fc--secondary hp-fs--sm">
          Windows용 설치 파일을 실행하고 안내에 따라 진행해 주세요. 이미 설치했다면 아래에서 확인해
          보세요.
        </p>
        <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
          {{ errorMessage }}
        </p>
        <ReadinessCheck
          v-if="open"
          :client="client"
          all-tools
          @progress-support="supportsProgress = $event"
          @identity-connection="identityConnected = $event === 'connected'"
        />
      </x-box>
    </details>
    <x-box contents-gap="medium">
      <p class="hp-fw--bold">2. AI와 기획 시작하기</p>
      <div class="new-app__client" :inert="preparing">
        <AiClientSelector v-model="client" label="기획에 사용할 AI" />
      </div>
      <p class="x-fc--tertiary hp-fs--sm">
        앱을 설명하면 {{ toolName }} 데스크톱 앱이 열려요. 준비된 문구를 전송하면 질문하며 기획을
        도와줘요.
      </p>
      <x-input-label for="gscode-app-idea">만들고 싶은 앱</x-input-label>
      <x-text-field
        id="gscode-app-idea"
        v-model="appIdea"
        :disabled="preparing"
        :maxlength="500"
        placeholder="예: 월별 매출과 부서별 실적을 비교하는 대시보드"
      />
      <x-button
        v-if="launchUrl"
        shape="solid"
        color="primary"
        :icon="preparing ? 'loading-01' : 'stars-01'"
        :disabled="preparing || !identityConnected"
        :href="launchUrl"
        :text="
          preparing
            ? `${toolName} 준비 중…`
            : progress === 'failed' || progress === 'startFailed' || progressError
              ? '다시 시도'
              : `${toolName}에서 기획 시작`
        "
        @click="startPlanning"
      />
      <x-button
        v-else
        shape="solid"
        color="primary"
        icon="stars-01"
        disabled
        :text="`${toolName}에서 기획 시작`"
      />
      <p v-if="!identityConnected && !preparing" class="x-fc--secondary hp-fs--sm">
        위의 설치 여부 확인에서 Git 작성자 연결을 완료한 뒤 기획을 시작해 주세요.
      </p>
      <p
        v-if="requested || progressError"
        :role="
          progress === 'failed' || progress === 'startFailed' || progressError ? 'alert' : 'status'
        "
        class="new-app__notice"
        aria-live="polite"
      >
        {{
          progressError ||
          (legacyRequested
            ? '앱 열기를 요청했어요. 브라우저의 열기 확인과 도우미 안내창을 확인해 주세요. 준비 상태를 보려면 설치 여부 확인을 먼저 진행해 주세요.'
            : progress
              ? launchProgressLabels[progress]
              : '시작 도우미를 열도록 요청했어요. 브라우저의 열기 확인과 로컬 연결을 허용해 주세요.')
        }}
      </p>
      <p class="x-fc--secondary hp-fs--sm">
        기획을 확인한 뒤 동의해야 프로젝트가 만들어져요. 로그인·연결 동의 화면이 나오면 직접 진행해
        주세요.
      </p>
    </x-box>
    <details class="new-app__panel hp-fs--sm">
      <summary class="new-app__summary hp-fw--bold">
        실행되지 않거나 다른 도구를 사용하시나요?
        <x-icon class="new-app__chevron" icon="chevron-down" size="sm" />
      </summary>
      <div class="new-app__group new-app__details x-fc--secondary">
        <p>
          도우미 설치 파일을 다시 실행해 보세요. 필요한 프로그램을 확인하고 설치가 끝나면 이어서
          준비해요. 설치·동의 화면이 나오면 진행해 주세요.
        </p>
        <p>
          회사 PC에서 설치가 차단되면 담당자에게 문의해 주세요. 직접 설정하려면 아래 안내를 이용해
          주세요.
        </p>
        <x-button
          class="hp-fit"
          icon="link-external-01"
          text="직접 설치·시작 안내"
          @click="manualOpen = true"
        />
      </div>
    </details>
    <template #action>
      <x-button v-if="preparing" text="준비 취소" @click="cancelPlanning" />
      <x-button text="닫기" @click="open = false" />
    </template>
  </x-modal>
  <ManualPluginGuideDialog v-model:open="manualOpen" :initial-client="client" />
</template>

<style scoped>
.new-app__client {
  max-width: 18rem;
}
.new-app__group {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.new-app__panel {
  padding: var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.new-app__notice {
  padding: var(--x-spacing-lg);
  line-height: 1.6;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.new-app__summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-md);
  list-style: none;
  cursor: pointer;
}
.new-app__summary::-webkit-details-marker {
  display: none;
}
.new-app__chevron {
  flex-shrink: 0;
  transition: transform 240ms ease;
}
.new-app__panel[open] > .new-app__summary .new-app__chevron {
  transform: rotate(180deg);
}
@supports (interpolate-size: allow-keywords) and selector(::details-content) {
  .new-app__panel {
    interpolate-size: allow-keywords;
  }
  .new-app__panel::details-content {
    block-size: 0;
    opacity: 0;
    overflow: clip;
    transition:
      block-size 260ms cubic-bezier(0.2, 0, 0, 1),
      opacity 180ms ease,
      content-visibility 260ms;
    transition-behavior: allow-discrete;
  }
  .new-app__panel[open]::details-content {
    block-size: auto;
    opacity: 1;
  }
}
@media (prefers-reduced-motion: reduce) {
  .new-app__chevron,
  .new-app__panel::details-content {
    transition: none;
  }
}
.new-app__details {
  margin-top: var(--x-spacing-md);
}
</style>
