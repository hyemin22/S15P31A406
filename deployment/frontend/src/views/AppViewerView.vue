<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ExternalLinkIcon, LoaderCircleIcon, RefreshCwIcon } from '@lucide/vue'
import { getProject, listProjects, type ProjectDetail } from '@/api/project'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import { appFrameStatus, appFrameUrl, PORTAL_RETURN_PARAM } from '@/lib/appFrame'
import { useRecentApps } from '@/lib/recentApps'
import FavoriteToggle from '@/components/project/FavoriteToggle.vue'
import { Button } from '@/components/ui/button'
import { Badge } from '@/components/ui/badge'
import { Skeleton } from '@/components/ui/skeleton'
import AppInfoDialog, { type AppInfo } from '@/components/project/AppInfoDialog.vue'
import { pageTitle } from '@/router/title'

const props = defineProps<{ projectId: number }>()
const route = useRoute()
const session = getSession()
const { recordVisit, forgetVisit } = useRecentApps()
const project = ref<ProjectDetail | null>(null)
const source = ref<URL | null>(null)
const frame = ref<HTMLIFrameElement>()
const loading = ref(false)
const frameLoading = ref(false)
const error = ref('')
const denied = ref(false)
const revision = ref(0)
const infoOpen = ref(false)
/** 운영 앱의 마지막 업데이트 일자. PROJ-02에는 없어서 「앱 정보」를 처음 열 때 PROJ-01에서 찾습니다. */
const lastPublishedAt = ref<string | null>()
let generation = 0
/** 마지막 업데이트 일자를 이미 찾은(찾는 중인) 조회 차례 */
let infoGeneration = 0
let frameTimer: ReturnType<typeof setTimeout> | undefined

function stopFrameTimer() {
  clearTimeout(frameTimer)
  frameTimer = undefined
}
function onFrameLoad() {
  stopFrameTimer()
  frameLoading.value = false
}
const preview = computed(() => route.query.environment === 'preview')
// 확인용 앱은 앱 스토어에 공개된 버전이 아니라서 마지막 업데이트 일자를 빼고 보여 줍니다.
const appInfo = computed<AppInfo | null>(() =>
  project.value
    ? { ...project.value, lastPublishedAt: preview.value ? undefined : lastPublishedAt.value }
    : null,
)
const attemptKey = computed(
  () => `gscode:app-login:${props.projectId}:${preview.value ? 'preview' : 'live'}`,
)

async function load() {
  const version = ++generation
  stopFrameTimer()
  frameLoading.value = false
  project.value = null
  source.value = null
  infoOpen.value = false
  lastPublishedAt.value = undefined
  error.value = ''
  denied.value = false
  loading.value = true
  /** 앱 상태로 보아 이 주소로는 더 이상 열 수 없는지(일시적인 통신 오류와 구분) */
  let unavailable = false
  try {
    if (!Number.isSafeInteger(props.projectId) || props.projectId <= 0)
      throw new Error('앱을 찾지 못했습니다.')
    if (
      route.query.environment !== undefined &&
      !['live', 'preview'].includes(String(route.query.environment))
    )
      throw new Error('앱 주소를 확인해 주세요.')
    const result = await getProject(props.projectId)
    if (version !== generation) return
    const privileged = session.info.value?.roles.some(
      (role) => role === 'ADMIN' || role === 'REVIEWER',
    )
    const owner = String(result.owner.memberId) === String(session.info.value?.memberId)
    unavailable = true
    if (preview.value && !owner && !privileged) {
      denied.value = true
      throw new Error('확인용 앱은 담당자와 승인자·관리자만 볼 수 있어요.')
    }
    if (
      preview.value
        ? !result.developImageName || !['DEVELOPING', 'OPERATING'].includes(result.status)
        : result.status !== 'OPERATING' || !result.deployImageName
    )
      throw new Error('지금은 접속할 수 없는 앱입니다. 배포 상태를 확인해 주세요.')
    unavailable = false
    project.value = result
    source.value = appFrameUrl(result, preview.value ? 'preview' : 'live', window.location.origin)
    remember(result)
    document.title = pageTitle(result.name + (preview.value ? ' (확인용)' : ''))
    frameLoading.value = true
    frameTimer = setTimeout(() => {
      if (version !== generation) return
      frameLoading.value = false
      error.value = '앱 연결이 지연되고 있어요. 다시 시도하거나 새 탭에서 열어 확인해 주세요.'
    }, 20_000)
  } catch (failure) {
    if (version !== generation) return
    // 더 이상 열 수 없는 앱(없음 · 폐기 · 중지, 권한 없음)은 최근 방문에서 뺍니다. 일시적인 오류는 그대로 둡니다.
    if (unavailable || (failure instanceof ApiError && failure.status === 404)) forget()
    error.value =
      failure instanceof ApiError || failure instanceof Error
        ? failure.message
        : '앱을 불러오지 못했습니다.'
  } finally {
    if (version === generation) loading.value = false
  }
}

/** 최근 방문 기록. 확인용과 운영 앱은 따로 기억합니다. */
function remember(result: ProjectDetail) {
  const memberId = session.info.value?.memberId
  if (memberId)
    recordVisit(memberId, {
      projectId: result.projectId,
      name: result.name,
      environment: preview.value ? 'preview' : 'live',
    })
}
function forget() {
  const memberId = session.info.value?.memberId
  if (memberId) forgetVisit(memberId, props.projectId, preview.value ? 'preview' : 'live')
}

/** iframe은 그대로 두고 앱 정보 창만 엽니다. */
async function openInfo() {
  infoOpen.value = true
  if (preview.value || !project.value || infoGeneration === generation) return
  const version = (infoGeneration = generation)
  const { projectId, domain } = project.value
  try {
    // 도메인은 앱마다 하나뿐이라 도메인으로 찾으면 결과가 몇 개 되지 않습니다.
    const result = await listProjects({ keyword: domain, status: ['OPERATING'], size: 50 })
    if (version !== generation) return
    const found = result.data.find((app) => app.projectId === projectId)
    if (found) lastPublishedAt.value = found.lastPublishedAt
  } catch {
    // 일자 줄만 빼고 나머지 정보는 보여 줍니다. 다음에 열 때 다시 찾습니다.
    if (version === generation) infoGeneration = 0
  }
}

function retry() {
  try {
    sessionStorage.removeItem(attemptKey.value)
  } catch {
    /* 저장소가 막혀도 새로고침은 가능합니다. */
  }
  revision.value++
  void load()
}

function onMessage(event: MessageEvent) {
  if (!source.value) return
  const status = appFrameStatus(event, frame.value?.contentWindow, source.value.origin)
  if (status === null) return
  stopFrameTimer()
  frameLoading.value = false
  if (status === 401) {
    // 앱 호스트의 쿠키는 앱 주소에서만 발급합니다. 플랫폼 JWT를 iframe이나 URL로 보내지 않습니다.
    try {
      const previous = Number(sessionStorage.getItem(attemptKey.value) || 0)
      if (Date.now() - previous > 120_000) {
        sessionStorage.setItem(attemptKey.value, String(Date.now()))
        const target = new URL(source.value)
        target.searchParams.set(
          PORTAL_RETURN_PARAM,
          `/apps/${props.projectId}/view?environment=${preview.value ? 'preview' : 'live'}`,
        )
        window.location.assign(target.href)
        return
      }
    } catch {
      /* 자동 왕복을 반복하지 않고 직접 열기를 제공합니다. */
    }
    error.value = '앱 로그인을 연결하지 못했어요. 새 탭에서 열어 확인하거나 다시 시도해 주세요.'
  } else {
    denied.value = status === 403
    if (status === 403 || status === 404) forget()
    error.value =
      status === 403
        ? '이 앱에 접근할 권한이 없어요.'
        : status === 404
          ? '앱이 중지되었거나 아직 배포되지 않았어요.'
          : '앱 서버에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.'
  }
}

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => {
  generation++
  stopFrameTimer()
  window.removeEventListener('message', onMessage)
})
watch(
  () => [props.projectId, route.query.environment],
  () => void load(),
  { immediate: true },
)
</script>

<template>
  <section class="flex min-h-0 flex-1 flex-col" aria-label="앱 화면">
    <header
      class="flex min-h-14 shrink-0 flex-wrap items-center justify-between gap-2 border-b bg-card px-4 py-2 md:px-6"
    >
      <div class="flex min-w-0 items-center gap-2">
        <Skeleton v-if="loading" class="h-6 w-40" />
        <h2 v-else class="truncate text-card-title font-semibold">
          {{ project?.name || '앱 열기' }}
        </h2>
        <FavoriteToggle
          v-if="project && !preview && project.status === 'OPERATING'"
          :project-id="project.projectId"
          :name="project.name"
          :favorite="project.favorite"
        />
        <Badge v-if="preview" class="shrink-0 bg-warning-soft text-warning-soft-foreground"
          >확인용</Badge
        >
      </div>
      <div class="flex items-center gap-1">
        <Button v-if="project" variant="ghost" size="sm" @click="openInfo">앱 정보</Button>
        <Button v-if="source && !denied" variant="ghost" size="sm" as-child>
          <a :href="source.href" target="_blank" rel="noopener noreferrer"
            ><ExternalLinkIcon aria-hidden="true" />새 탭에서 열기</a
          >
        </Button>
        <Button
          v-if="project"
          variant="ghost"
          size="icon-sm"
          aria-label="앱 새로고침"
          @click="retry"
          ><RefreshCwIcon aria-hidden="true"
        /></Button>
      </div>
    </header>
    <div class="relative flex min-h-0 flex-1 flex-col">
      <div v-if="error" class="flex flex-col items-start gap-3 p-6">
        <p role="alert" class="text-danger">{{ error }}</p>
        <Button variant="outline" @click="retry">다시 시도</Button>
      </div>
      <!-- 앱 내용의 모양은 알 수 없으니 스켈레톤 대신 본문 가운데에 스피너를 둡니다. iframe은 아래에 그대로 둡니다. -->
      <iframe
        v-else-if="source"
        :key="`${source.href}:${revision}`"
        ref="frame"
        :src="source.href"
        :title="project?.name"
        sandbox="allow-scripts allow-same-origin allow-forms allow-downloads allow-popups"
        referrerpolicy="no-referrer"
        allowfullscreen
        class="block min-h-0 w-full flex-1 border-0 bg-background"
        @load="onFrameLoad"
      />
      <div
        v-if="loading || (frameLoading && !error)"
        role="status"
        aria-live="polite"
        data-testid="app-loading"
        class="absolute inset-0 flex flex-col items-center justify-center gap-3 bg-background"
      >
        <LoaderCircleIcon
          class="size-8 animate-spin text-muted-foreground motion-reduce:animate-none"
          aria-hidden="true"
        />
        <p class="text-caption text-muted-foreground">앱을 여는 중…</p>
      </div>
    </div>
    <AppInfoDialog v-model:open="infoOpen" :app="appInfo" />
  </section>
</template>
