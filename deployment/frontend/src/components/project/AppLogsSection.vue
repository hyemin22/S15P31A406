<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { getAppLogs, type AppLogEnv, type AppLogLevel, type AppLogs } from '@/api/appLogs'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { buildAppLogPrompt, ENV_LABELS, LEVEL_LABELS, promptEntries } from '@/lib/appLogPrompt'
import { formatDateTime } from '@/lib/format'
import type { XBadgeColor } from '@/components/x'

/**
 * 앱 상세의 「서버 로그」(LOG-01, S15P31A406-337). 확인용 · 공개 중 하나를 골라 최근 24시간의 중요도별 건수를 보여 주고,
 * 「상세 보기」로 오류 · 경고 로그를, 「프롬프트 복사」로 AI 도구에 붙여 넣을 수정 요청을 줍니다.
 * 정적 앱은 서버가 없어 API를 부르지 않고 안내만 보여 줍니다. 볼 수 있는 사람(담당 현업자 · 관리자)은 서버가 다시 확인합니다.
 */
const props = defineProps<{
  project: ProjectDetail
}>()

const ENVS: AppLogEnv[] = ['DEV', 'PROD']
const ENV_ITEMS = ENVS.map((value) => ({ value, text: ENV_LABELS[value] }))
/** 늘 보이는 중요도. DEBUG · TRACE는 있을 때만 보여 줍니다. */
const MAIN_LEVELS: AppLogLevel[] = ['ERROR', 'WARN', 'INFO']
/** 오류는 error, 경고는 warning, 나머지는 중립 배지입니다. */
const LEVEL_COLORS: Record<AppLogLevel, XBadgeColor> = {
  ERROR: 'error',
  WARN: 'warning',
  INFO: 'neutral',
  DEBUG: 'neutral',
  TRACE: 'neutral',
}

const isStatic = computed(() => props.project.type === 'STATIC_WEBSITE')
const deployed = (target: AppLogEnv) =>
  !!(target === 'DEV' ? props.project.developImageName : props.project.deployImageName)

const env = ref<AppLogEnv>(deployed('DEV') || !deployed('PROD') ? 'DEV' : 'PROD')
const loading = ref(false)
const error = ref('')
const logs = ref<AppLogs | null>(null)
const detailOpen = ref(false)
const copied = ref(false)

const shownLevels = computed(() =>
  (['ERROR', 'WARN', 'INFO', 'DEBUG', 'TRACE'] as const).filter(
    (level) => MAIN_LEVELS.includes(level) || (logs.value?.counts[level] ?? 0) > 0,
  ),
)
const canCopy = computed(() => !!logs.value && promptEntries(logs.value).length > 0)

let requestSeq = 0

async function load() {
  logs.value = null
  error.value = ''
  copied.value = false
  if (isStatic.value || !deployed(env.value)) return
  const seq = ++requestSeq
  loading.value = true
  try {
    const result = await getAppLogs(props.project.projectId, {
      env: env.value,
      range: '24h',
      level: 'WARN',
      limit: 100,
    })
    if (seq === requestSeq) logs.value = result
  } catch (cause) {
    if (seq !== requestSeq) return
    error.value =
      cause instanceof ApiError ? cause.message : '로그를 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

async function copyPrompt() {
  if (!logs.value) return
  await navigator.clipboard.writeText(buildAppLogPrompt(logs.value))
  copied.value = true
}

watch(env, load, { immediate: true })
</script>

<template>
  <x-page-contents>
    <x-box title="서버 로그" contents-gap="medium">
      <p v-if="isStatic" class="x-fc--secondary">
        정적 앱은 서버가 없어 로그가 없습니다. 화면 오류는 브라우저 개발자 도구에서 확인해 주세요.
      </p>
      <template v-else>
        <x-segment-button
          :model-value="env"
          :items="ENV_ITEMS"
          label="로그 환경"
          @update:model-value="env = $event as AppLogEnv"
        />

        <p v-if="!deployed(env)" class="x-fc--secondary">아직 이 환경에 배포하지 않았습니다.</p>
        <p v-else-if="loading" role="status" class="x-fc--secondary hp-fs--sm">
          로그를 불러오는 중입니다.
        </p>
        <div v-else-if="error" class="app-logs__error">
          <p role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
          <x-button size="small" text="다시 시도" @click="load" />
        </div>
        <template v-else-if="logs">
          <p class="x-fc--secondary hp-fs--sm">최근 24시간, 지금 배포된 이미지 기준입니다.</p>
          <ul class="app-logs__counts" aria-label="중요도별 건수">
            <li v-for="level in shownLevels" :key="level" :data-level="level">
              <x-status-badge :color="LEVEL_COLORS[level]">
                {{ LEVEL_LABELS[level] }} {{ logs.counts[level] ?? 0 }}
              </x-status-badge>
            </li>
          </ul>
          <x-divider />
          <div class="app-logs__actions">
            <x-button
              size="small"
              icon="notification-text"
              text="상세 보기"
              @click="detailOpen = true"
            />
            <x-button
              size="small"
              icon="copy-01"
              :disabled="!canCopy"
              :text="copied ? '복사했습니다' : '프롬프트 복사'"
              @click="copyPrompt"
            />
          </div>
        </template>
      </template>
    </x-box>
  </x-page-contents>

  <x-modal
    v-if="logs"
    v-model:open="detailOpen"
    size="large"
    :title="`${ENV_LABELS[logs.env]} 서버 로그`"
  >
    <p class="x-fc--tertiary hp-fs--sm">
      최근 24시간의 오류 · 경고입니다. 같은 로그는 묶었고, 비밀값은 가렸습니다.
    </p>
    <p v-if="!logs.entries.length" class="x-fc--secondary hp-fs--sm">
      최근 24시간에 오류 · 경고 로그가 없습니다.
    </p>
    <ol v-else class="app-logs__entries" aria-label="로그 목록">
      <li
        v-for="(entry, index) in logs.entries"
        :key="index"
        data-testid="app-log-entry"
        class="app-logs__entry"
      >
        <div class="app-logs__meta x-fc--secondary hp-fs--sm">
          <x-badge :color="LEVEL_COLORS[entry.level]" size="small">
            {{ LEVEL_LABELS[entry.level] }}
          </x-badge>
          <span>{{ entry.source }}</span>
          <span v-if="entry.count > 1">×{{ entry.count }}</span>
          <span>{{ formatDateTime(entry.lastAt) }}</span>
          <span v-if="entry.logger" class="hp-break">{{ entry.logger }}</span>
        </div>
        <p class="hp-break hp-pre">{{ entry.message }}</p>
        <pre v-if="entry.stackTrace" class="app-logs__stack hp-fs--sm">{{ entry.stackTrace }}</pre>
      </li>
    </ol>
    <p v-if="logs.truncated" class="x-fc--secondary hp-fs--sm">
      로그가 많아 최근 {{ logs.scannedLines }}줄만 읽었습니다.
    </p>
    <template #action>
      <x-button size="small" text="닫기" @click="detailOpen = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.app-logs__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.app-logs__counts,
.app-logs__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm);
}
.app-logs__entries {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.app-logs__entry {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.app-logs__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.app-logs__stack {
  max-height: 240px;
  margin: 0;
  padding: var(--x-spacing-md);
  overflow: auto;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
  white-space: pre;
}
</style>
