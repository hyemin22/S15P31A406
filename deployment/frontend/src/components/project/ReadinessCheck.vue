<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { LauncherClient } from '@/lib/launcher'
import {
  listenForReadiness,
  readinessLaunchUrl,
  readinessPort,
  readinessLabels,
  type ReadinessReport,
  type ReadinessStatus,
} from '@/lib/readiness'

const props = defineProps<{ client: LauncherClient; allTools?: boolean }>()
const emit = defineEmits<{
  'progress-support': [supported: boolean]
  'identity-connection': [status: 'idle' | 'connected' | 'failed' | 'unsupported']
}>()
const report = ref<ReadinessReport | null>(null)
const visibleTools = computed(() => {
  const tools = report.value?.tools
  // AI 준비 상태는 데스크톱 앱 설치 여부로 판단한다.
  function aiStatus(client: LauncherClient): ReadinessStatus | undefined {
    if (!tools) return undefined
    return client === 'claude' ? tools.claudeDesktop : tools.codexDesktop
  }
  if (props.allTools) {
    return [
      { label: 'Git', status: tools?.git },
      { label: 'Codex', status: aiStatus('codex') },
      { label: 'Claude', status: aiStatus('claude') },
      { label: 'WSL2', status: tools?.wsl },
      { label: 'Docker', status: tools?.docker },
    ]
  }
  return [
    { label: props.client === 'claude' ? 'Claude' : 'Codex', status: aiStatus(props.client) },
    { label: 'Git', status: tools?.git },
    { label: 'WSL2', status: tools?.wsl },
    { label: 'Docker', status: tools?.docker },
  ]
})
const error = ref('')
const waiting = ref(false)
const requestId = ref(crypto.randomUUID())
const port = ref(readinessPort())
const launchUrl = computed(() => readinessLaunchUrl(requestId.value, props.client, port.value))
let stopListening: (() => void) | undefined

function stop(resetIdentity = true) {
  stopListening?.()
  stopListening = undefined
  waiting.value = false
  requestId.value = crypto.randomUUID()
  port.value = readinessPort()
  if (resetIdentity) emit('identity-connection', 'idle')
}
function check(event: MouseEvent) {
  if (waiting.value) {
    event.preventDefault()
    return
  }
  error.value = ''
  report.value = null
  emit('progress-support', false)
  emit('identity-connection', 'idle')
  try {
    stopListening = listenForReadiness(
      requestId.value,
      props.client,
      (result) => {
        report.value = result
        emit('progress-support', result.supportsPlanProgress === true)
        emit('identity-connection', result.identityConnection ?? 'unsupported')
        stop(false)
      },
      () => {
        stop()
        error.value =
          '응답을 받지 못했어요. 시작 도우미 열기와 브라우저의 로컬 연결을 허용한 뒤 다시 확인해 주세요. 이전 버전이면 새 설치기로 복구·업데이트해 주세요.'
      },
      port.value,
    )
    waiting.value = true
  } catch {
    event.preventDefault()
    stop()
    error.value =
      '이 브라우저에서는 설치 확인을 시작하지 못했어요. 최신 브라우저에서 다시 시도해 주세요.'
  }
}
watch(
  () => props.client,
  () => stop(),
)
onBeforeUnmount(() => stop())
</script>

<template>
  <div class="readiness-check">
    <p class="hp-fw--bold">이미 설치했는지 확인하기</p>
    <dl class="readiness-check__results" aria-live="polite" :aria-busy="waiting">
      <template v-for="tool in visibleTools" :key="tool.label">
        <dt>{{ tool.label }}</dt>
        <dd>
          <x-badge
            shape="dot"
            :color="
              tool.status === 'detected'
                ? 'success'
                : tool.status === 'notDetected'
                  ? 'error'
                  : 'neutral'
            "
            :text="tool.status ? readinessLabels[tool.status] : '아직 확인 전'"
          />
        </dd>
      </template>
    </dl>
    <x-button
      :href="launchUrl"
      :disabled="waiting"
      :text="waiting ? '설치 확인 중' : '설치 여부 확인'"
      @click="check"
    />
    <x-button v-if="waiting" text="확인 취소" @click="stop()" />
    <p v-if="report?.identityConnection === 'connected'" class="hp-fs--sm">
      현재 로그인한 사용자의 Git 작성자 정보를 연결했어요.
    </p>
    <p
      v-else-if="report?.identityConnection === 'failed'"
      role="alert"
      class="x-fc--error hp-fs--sm"
    >
      설치 상태는 확인했지만 Git 작성자 정보를 연결하지 못했어요. 설치 여부 확인을 다시 눌러 주세요.
    </p>
    <p v-else-if="report?.identityConnection === 'unsupported'" class="hp-fs--sm">
      Git 작성자 자동 연결을 지원하지 않거나 포털 연결 설정이 달라요. 이 포털에서 받은 최신 설치기로
      복구·업데이트한 뒤 다시 확인해 주세요.
    </p>
    <p v-if="error" role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
  </div>
</template>

<style scoped>
.readiness-check {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.readiness-check__results {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--x-spacing-sm);
  margin: var(--x-spacing-md) 0;
}
.readiness-check__results dd {
  margin: 0;
}
</style>
