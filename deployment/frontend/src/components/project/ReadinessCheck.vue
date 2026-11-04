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
const emit = defineEmits<{ 'progress-support': [supported: boolean] }>()
const report = ref<ReadinessReport | null>(null)
const visibleTools = computed(() => {
  const tools = report.value?.tools
  // 도우미는 CLI로 연결을 준비하고 데스크톱 앱에서 대화를 시작한다.
  function aiStatus(client: LauncherClient): ReadinessStatus | undefined {
    if (!tools) return undefined
    const statuses =
      client === 'claude'
        ? [tools.claudeCli, tools.claudeDesktop]
        : [tools.codexCli, tools.codexDesktop]
    return statuses.includes('notDetected')
      ? 'notDetected'
      : statuses.every((status) => status === 'detected')
        ? 'detected'
        : 'unknown'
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

function stop() {
  stopListening?.()
  stopListening = undefined
  waiting.value = false
  requestId.value = crypto.randomUUID()
  port.value = readinessPort()
}
function check(event: MouseEvent) {
  if (waiting.value) {
    event.preventDefault()
    return
  }
  error.value = ''
  report.value = null
  emit('progress-support', false)
  try {
    stopListening = listenForReadiness(
      requestId.value,
      props.client,
      (result) => {
        report.value = result
        emit('progress-support', result.supportsPlanProgress === true)
        stop()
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
watch(() => props.client, stop)
onBeforeUnmount(stop)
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
    <x-button v-if="waiting" text="확인 취소" @click="stop" />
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
