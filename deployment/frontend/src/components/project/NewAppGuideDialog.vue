<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from '@/api/http'
import { downloadStarter } from '@/api/plugin'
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
const legacyRequested = ref(false)
let stopProgress: (() => void) | undefined
function stopWatchingProgress() {
  stopProgress?.()
  stopProgress = undefined
  preparing.value = false
}
function startPlanning(event: MouseEvent) {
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
        if (['requested', 'failed', 'startFailed', 'busy'].includes(state)) {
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
const downloaded = ref(false)
const includeDocker = ref(false)
const errorMessage = ref('')
const manualOpen = ref(false)
const client = ref<LauncherClient>('codex')
watch([client, includeDocker], () => {
  downloaded.value = false
})
const toolName = computed(() => clientName(client.value))
const installerName = computed(() =>
  client.value === 'claude' ? 'GSCode-Claude-설치하기.cmd' : 'GSCode-Codex-설치하기.cmd',
)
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
})
watch(open, (value) => {
  stopWatchingProgress()
  progress.value = null
  progressError.value = ''
  supportsProgress.value = false
  legacyRequested.value = false
  if (value) {
    progressPort.value = readinessPort()
    requestId.value = crypto.randomUUID()
    requested.value = false
    errorMessage.value = ''
  }
})

async function download() {
  if (downloading.value) return
  errorMessage.value = ''
  downloading.value = true
  try {
    const selected = client.value
    const docker = includeDocker.value
    await downloadStarter(selected, docker)
    downloaded.value = client.value === selected && includeDocker.value === docker
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError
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
        처음 사용하시나요?
        <x-icon class="new-app__chevron" icon="chevron-down" size="sm" />
      </summary>
      <div class="new-app__group new-app__details">
        <div :inert="preparing"><AiClientSelector v-model="client" /></div>
        <ReadinessCheck
          v-if="open"
          :client="client"
          @progress-support="supportsProgress = $event"
        />
        <x-checkbox v-model="includeDocker" text="Docker도 함께 준비하기 (앱 로컬 실행용)" />
        <x-button
          :icon="downloading ? 'loading-01' : 'download-02'"
          :disabled="downloading"
          :text="downloading ? '파일 준비 중' : `${toolName} 설치 파일 다운로드`"
          @click="download"
        />
        <p :role="downloaded ? 'status' : undefined" class="hp-fs--sm">
          {{
            downloaded
              ? '방금 받은 ZIP 파일을 새 폴더에 풀고'
              : '다운로드 후 ZIP 파일을 새 폴더에 풀고'
          }}
          <strong>{{ installerName }}</strong
          >를 실행하세요. 설치가 끝나면 아래 기획 시작 버튼을 눌러 주세요.
        </p>
        <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
          {{ errorMessage }}
        </p>
      </div>
    </details>
    <p class="x-fc--tertiary">
      앱을 설명하면 {{ toolName }} 데스크톱 앱이 열려요. 준비된 문구를 전송하면 질문하며 기획을
      도와줘요.
    </p>
    <div class="new-app__group">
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
        :disabled="preparing"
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
    </div>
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
      <x-button text="닫기" @click="open = false" />
    </template>
  </x-modal>
  <ManualPluginGuideDialog v-model:open="manualOpen" :initial-client="client" />
</template>

<style scoped>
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
