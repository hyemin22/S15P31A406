<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '@/api/http'
import { downloadStarter } from '@/api/plugin'
import { clientName, planLaunchUrl, type LauncherClient } from '@/lib/launcher'
import ManualPluginGuideDialog from './ManualPluginGuideDialog.vue'
import AiClientSelector from './AiClientSelector.vue'

const open = defineModel<boolean>('open', { required: true })
const appIdea = ref('')
const saveOnly = ref(false)
const requestId = ref(crypto.randomUUID())
const requested = ref(false)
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
  client.value === 'claude' ? 'Install-GSCode-Claude.cmd' : 'Install-GSCode-Codex.cmd',
)
const launchUrl = computed(() => {
  try {
    return planLaunchUrl(appIdea.value, requestId.value, saveOnly.value, client.value)
  } catch {
    return ''
  }
})

watch([appIdea, saveOnly, client], () => {
  requestId.value = crypto.randomUUID()
  requested.value = false
})
watch(open, (value) => {
  if (value) {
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
    <p class="x-fc--tertiary">
      앱을 설명하면 {{ toolName }} 데스크톱 앱이 열려요. 준비된 문구를 전송하면 질문하며 기획을
      도와줘요.
    </p>
    <div class="new-app__group">
      <AiClientSelector v-model="client" />
      <x-input-label for="gscode-app-idea">만들고 싶은 앱</x-input-label>
      <x-text-field
        id="gscode-app-idea"
        v-model="appIdea"
        :maxlength="500"
        placeholder="예: 월별 매출과 부서별 실적을 비교하는 대시보드"
      />
      <x-checkbox v-model="saveOnly" text="지금은 프로젝트 생성 없이 기획만 저장할게요" />
      <x-button
        v-if="launchUrl"
        shape="solid"
        color="primary"
        icon="stars-01"
        :href="launchUrl"
        :text="`${toolName}에서 기획 시작`"
        @click="requested = true"
      />
      <x-button
        v-else
        shape="solid"
        color="primary"
        icon="stars-01"
        disabled
        :text="`${toolName}에서 기획 시작`"
      />
      <p v-if="requested" role="status" class="new-app__notice hp-fs--sm">
        시작 도우미를 열도록 요청했어요. 브라우저에서 열기 확인이 나오면 허용해 주세요.
        {{ toolName }} 앱이 열리면 준비된 문구를 전송해 주세요. 앱이 열리지 않으면 아래 설치 안내를
        확인해 주세요.
      </p>
      <p class="x-fc--secondary hp-fs--sm">
        기획을 확인한 뒤 동의해야 프로젝트가 만들어져요. 로그인·연결 동의 화면이 나오면 직접 진행해
        주세요.
      </p>
    </div>
    <div class="new-app__group new-app__panel">
      <p class="hp-fw--bold">처음 사용하시나요?</p>
      <p class="x-fc--secondary hp-fs--sm">
        시작 도우미를 처음 한 번만 실행해 주세요. {{ toolName }} 앱과 Git이 없으면
        다운로드·설치하고, GSCode 플러그인과 연결도 준비해 줘요. 이미 설치된 프로그램은 그대로
        사용해요. 다운로드한 설치 파일을 실행하면 선택한 도구의 설치가 바로 시작돼요.
      </p>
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
        >를 실행하세요. 설치가 끝나면 위의 기획 시작 버튼을 눌러 주세요.
      </p>
      <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
        {{ errorMessage }}
      </p>
    </div>
    <details class="new-app__panel hp-fs--sm">
      <summary class="new-app__summary hp-fw--bold">
        실행되지 않거나 다른 도구를 사용하시나요?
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
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.new-app__summary {
  cursor: pointer;
}
.new-app__details {
  margin-top: var(--x-spacing-md);
}
</style>
