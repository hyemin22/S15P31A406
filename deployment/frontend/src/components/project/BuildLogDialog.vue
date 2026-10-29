<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { getBuildLog, type BuildLog } from '@/api/deployment'
import { ApiError } from '@/api/http'

/**
 * 실패한 확인용 배포의 빌드 로그(DEP-10)를 창으로 보여 줍니다. 창을 열 때마다 받아 오고, 끝부분(오류가 있는 곳)부터 보이게 맨 아래로 내립니다.
 * 창을 여는 버튼은 trigger 슬롯에 넣습니다.
 */
const props = defineProps<{
  deploymentId: string
}>()

const loading = ref(false)
const error = ref('')
const buildLog = ref<BuildLog | null>(null)
const copied = ref(false)
const logBox = ref<HTMLPreElement | null>(null)

async function load() {
  loading.value = true
  error.value = ''
  copied.value = false
  try {
    buildLog.value = await getBuildLog(props.deploymentId)
    loading.value = false
    await nextTick()
    scrollToBottom()
  } catch (cause) {
    buildLog.value = null
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '빌드 로그를 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loading.value = false
  }
}

function scrollToBottom() {
  const box = logBox.value
  if (box) box.scrollTop = box.scrollHeight
}

async function copy() {
  if (!buildLog.value) return
  await navigator.clipboard.writeText(buildLog.value.log)
  copied.value = true
}

const open = ref(false)

/** 창을 열 때마다 로그를 새로 받습니다. */
function show() {
  open.value = true
  void load()
}
</script>

<template>
  <!-- 창을 여는 버튼(trigger 슬롯)을 누르면 엽니다. 감싼 요소는 배치에 끼어들지 않습니다. -->
  <span class="build-log-trigger" @click="show">
    <slot name="trigger" />
  </span>
  <x-modal v-model:open="open" size="large" title="빌드 로그">
    <p class="x-fc--tertiary hp-fs--sm">
      확인용 배포가 실패한 빌드의 로그입니다. 오류는 보통 끝부분에 있습니다.
    </p>
    <p v-if="loading" role="status" class="x-fc--secondary hp-fs--sm">
      빌드 로그를 불러오는 중입니다.
    </p>
    <div v-else-if="error" class="build-log__error">
      <p role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
      <x-button size="small" text="다시 시도" @click="load" />
    </div>
    <template v-else-if="buildLog">
      <p v-if="buildLog.truncated" class="x-fc--secondary hp-fs--sm">
        로그가 길어 뒷부분만 보여 줍니다.
      </p>
      <pre
        ref="logBox"
        data-testid="build-log"
        tabindex="0"
        aria-label="빌드 로그 내용"
        class="build-log__content hp-fs--sm"
        >{{ buildLog.log || '로그가 비어 있습니다.' }}</pre>
    </template>
    <template v-if="buildLog && !loading && !error" #left-action>
      <x-button size="small" icon="download-02" text="맨 아래로" @click="scrollToBottom" />
    </template>
    <template #action>
      <x-button
        v-if="buildLog && !loading && !error"
        size="small"
        icon="copy-01"
        :text="copied ? '복사했습니다' : '복사'"
        @click="copy"
      />
      <x-button size="small" text="닫기" @click="open = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.build-log-trigger {
  display: contents;
}
.build-log__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.build-log__content {
  max-height: 60dvh;
  min-height: 0;
  margin: 0;
  padding: var(--x-spacing-md);
  overflow: auto;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
  white-space: pre;
}
</style>
