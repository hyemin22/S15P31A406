<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CopyIcon, ScrollTextIcon } from '@lucide/vue'
import { getAppLogs, type AppLogEnv, type AppLogLevel, type AppLogs } from '@/api/appLogs'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { buildAppLogPrompt, ENV_LABELS, LEVEL_LABELS, promptEntries } from '@/lib/appLogPrompt'
import { formatDateTime } from '@/lib/format'
import { Badge, type BadgeVariants } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import SectionCard from '@/components/common/SectionCard.vue'

/**
 * 앱 상세의 「서버 로그」(LOG-01, S15P31A406-337). 확인용 · 공개 중 하나를 골라 최근 24시간의 중요도별 건수를 보여 주고,
 * 「상세 보기」로 오류 · 경고 로그를, 「프롬프트 복사」로 AI 도구에 붙여 넣을 수정 요청을 줍니다.
 * 정적 앱은 서버가 없어 API를 부르지 않고 안내만 보여 줍니다. 볼 수 있는 사람(담당 현업자 · 관리자)은 서버가 다시 확인합니다.
 */
const props = defineProps<{
  project: ProjectDetail
}>()

const ENVS: AppLogEnv[] = ['DEV', 'PROD']
/** 늘 보이는 중요도. DEBUG · TRACE는 있을 때만 보여 줍니다. */
const MAIN_LEVELS: AppLogLevel[] = ['ERROR', 'WARN', 'INFO']
const LEVEL_VARIANTS: Record<AppLogLevel, BadgeVariants['variant']> = {
  ERROR: 'destructive',
  WARN: 'secondary',
  INFO: 'outline',
  DEBUG: 'outline',
  TRACE: 'outline',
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
  <SectionCard title="서버 로그">
    <p v-if="isStatic" class="text-muted-foreground">
      정적 앱은 서버가 없어 로그가 없습니다. 화면 오류는 브라우저 개발자 도구에서 확인해 주세요.
    </p>
    <template v-else>
      <div role="group" aria-label="로그 환경" class="flex gap-2">
        <Button
          v-for="item in ENVS"
          :key="item"
          size="sm"
          :variant="env === item ? 'default' : 'outline'"
          :aria-pressed="env === item"
          @click="env = item"
        >
          {{ ENV_LABELS[item] }}
        </Button>
      </div>

      <p v-if="!deployed(env)" class="text-muted-foreground">아직 이 환경에 배포하지 않았습니다.</p>
      <p v-else-if="loading" role="status" class="text-caption text-muted-foreground">
        로그를 불러오는 중입니다.
      </p>
      <div v-else-if="error" class="flex flex-col items-start gap-2">
        <p role="alert" class="text-caption text-danger">{{ error }}</p>
        <Button variant="outline" size="sm" @click="load">다시 시도</Button>
      </div>
      <template v-else-if="logs">
        <p class="text-caption text-muted-foreground">
          최근 24시간, 지금 배포된 이미지 기준입니다.
        </p>
        <ul class="flex flex-wrap gap-2" aria-label="중요도별 건수">
          <li v-for="level in shownLevels" :key="level" :data-level="level">
            <Badge :variant="LEVEL_VARIANTS[level]">
              {{ LEVEL_LABELS[level] }} {{ logs.counts[level] ?? 0 }}
            </Badge>
          </li>
        </ul>
        <div class="flex flex-wrap gap-2 border-t pt-4">
          <Button variant="outline" size="sm" @click="detailOpen = true">
            <ScrollTextIcon aria-hidden="true" />상세 보기
          </Button>
          <Button variant="outline" size="sm" :disabled="!canCopy" @click="copyPrompt">
            <CopyIcon aria-hidden="true" />{{ copied ? '복사했습니다' : '프롬프트 복사' }}
          </Button>
        </div>
      </template>
    </template>
  </SectionCard>

  <Dialog v-if="logs" v-model:open="detailOpen">
    <DialogContent class="flex max-h-[85dvh] flex-col text-body sm:max-w-3xl">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">
          {{ ENV_LABELS[logs.env] }} 서버 로그
        </DialogTitle>
        <DialogDescription class="text-caption">
          최근 24시간의 오류 · 경고입니다. 같은 로그는 묶었고, 비밀값은 가렸습니다.
        </DialogDescription>
      </DialogHeader>
      <p v-if="!logs.entries.length" class="text-caption text-muted-foreground">
        최근 24시간에 오류 · 경고 로그가 없습니다.
      </p>
      <ol v-else class="flex min-h-0 flex-col gap-3 overflow-auto" aria-label="로그 목록">
        <li
          v-for="(entry, index) in logs.entries"
          :key="index"
          data-testid="app-log-entry"
          class="flex flex-col gap-1 rounded-lg border p-3"
        >
          <div class="flex flex-wrap items-center gap-2 text-caption text-muted-foreground">
            <Badge :variant="LEVEL_VARIANTS[entry.level]">{{ LEVEL_LABELS[entry.level] }}</Badge>
            <span>{{ entry.source }}</span>
            <span v-if="entry.count > 1">×{{ entry.count }}</span>
            <span>{{ formatDateTime(entry.lastAt) }}</span>
            <span v-if="entry.logger" class="break-all">{{ entry.logger }}</span>
          </div>
          <p class="break-all whitespace-pre-wrap">{{ entry.message }}</p>
          <pre
            v-if="entry.stackTrace"
            class="max-h-60 overflow-auto rounded-lg bg-muted p-3 font-mono text-caption whitespace-pre"
            >{{ entry.stackTrace }}</pre>
        </li>
      </ol>
      <p v-if="logs.truncated" class="text-caption text-muted-foreground">
        로그가 많아 최근 {{ logs.scannedLines }}줄만 읽었습니다.
      </p>
      <DialogFooter>
        <DialogClose as-child>
          <Button variant="outline" size="sm">닫기</Button>
        </DialogClose>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
