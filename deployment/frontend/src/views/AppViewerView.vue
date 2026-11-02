<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { getProject, listProjects, type ProjectDetail } from '@/api/project'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import { appFrameStatus, appFrameUrl, authServerOrigin, PORTAL_RETURN_PARAM } from '@/lib/appFrame'
import { useRecentApps } from '@/lib/recentApps'
import NoticeBox from '@/components/common/NoticeBox.vue'
import FavoriteToggle from '@/components/project/FavoriteToggle.vue'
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
/**
 * 안내 상자의 종류. hidden: 상세(PROJ-02)가 404(삭제 · 공개 범위 밖, S15P31A406-424), denied: 앱 주소가 접근을 거절,
 * unavailable: 중지 · 미배포, failed: 일시적인 오류. 앞의 둘은 다시 시도해도 같아서 앱 스토어로 안내합니다.
 */
const errorKind = ref<'hidden' | 'denied' | 'unavailable' | 'failed'>('failed')
const NOTICE_TITLES = {
  hidden: '볼 수 없는 앱이에요',
  denied: '이 앱에 접근할 권한이 없어요',
  unavailable: '지금은 열 수 없는 앱이에요',
  failed: undefined,
} as const
const blocked = computed(() => errorKind.value === 'hidden' || errorKind.value === 'denied')
const revision = ref(0)
const infoOpen = ref(false)
/** 운영 앱의 마지막 업데이트 일자. PROJ-02에는 없어서 「앱 정보」를 처음 열 때 PROJ-01에서 찾습니다. */
const lastPublishedAt = ref<string | null>()
let generation = 0
/** 마지막 업데이트 일자를 이미 찾은(찾는 중인) 조회 차례 */
let infoGeneration = 0
let frameTimer: ReturnType<typeof setTimeout> | undefined
/** iframe이 열린 뒤 스피너를 걷는 차례. 로그인 필요 알림을 먼저 처리하도록 한 번 미룹니다. */
let settleTimer: ReturnType<typeof setTimeout> | undefined
/** 로그인하려고 창 전체를 앱 주소로 옮기는 중. 스피너를 걷지 않습니다. */
let leaving = false
/** 「공유 링크」를 복사했는지. 잠시 뒤 원래 글자로 돌아갑니다. */
const shareCopied = ref(false)
/** 복사 결과 안내. 화면 읽기 프로그램에도 읽힙니다. */
const shareNotice = ref('')
/** 클립보드를 못 쓸 때 주소를 직접 골라 복사하는 창 */
const shareFallbackOpen = ref(false)
let shareTimer: ReturnType<typeof setTimeout> | undefined
const PREVIEW_SHARE_NOTE = '확인용 주소는 담당 현업자·승인자·관리자만 열 수 있어요.'

function stopFrameTimer() {
  clearTimeout(frameTimer)
  frameTimer = undefined
  clearTimeout(settleTimer)
  settleTimer = undefined
}
/**
 * 로그인 왕복(앱 → 인증 서버 → 앱)은 iframe 안의 302라 load는 앱 첫 화면에서 한 번만 옵니다.
 * 인증 서버의 「로그인 필요」 화면이 보낸 알림은 그 화면의 load보다 먼저 줄을 서므로, 한 차례 미뤄 그 화면이 비치지 않게 합니다.
 */
function onFrameLoad() {
  clearTimeout(frameTimer)
  frameTimer = undefined
  clearTimeout(settleTimer)
  const version = generation
  settleTimer = setTimeout(() => {
    if (version === generation && !leaving) frameLoading.value = false
  })
}
const preview = computed(() => route.query.environment === 'preview')
// 확인용 앱은 앱 스토어에 공개된 버전이 아니라서 마지막 업데이트 일자를 빼고 보여 줍니다.
const appInfo = computed<AppInfo | null>(() =>
  project.value
    ? {
        ...project.value,
        lastPublishedAt: preview.value ? undefined : lastPublishedAt.value,
        accessScope: preview.value ? undefined : project.value.accessScope,
      }
    : null,
)
/** 플랫폼 밖에서 앱만 단독으로 여는 주소. 포털 경로나 복귀 파라미터 없이 검증된 앱 첫 화면 주소만 씁니다. */
const shareUrl = computed(() => (source.value ? `${source.value.origin}/` : ''))
const attemptKey = computed(
  () => `gscode:app-login:${props.projectId}:${preview.value ? 'preview' : 'live'}`,
)

async function load() {
  const version = ++generation
  stopFrameTimer()
  leaving = false
  frameLoading.value = false
  project.value = null
  source.value = null
  infoOpen.value = false
  resetShare()
  shareFallbackOpen.value = false
  lastPublishedAt.value = undefined
  error.value = ''
  denied.value = false
  errorKind.value = 'failed'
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
      errorKind.value = 'denied'
      throw new Error('확인용 앱은 담당자와 승인자·관리자만 볼 수 있어요.')
    }
    errorKind.value = 'unavailable'
    if (
      preview.value
        ? !result.developImageName || !['DEVELOPING', 'OPERATING'].includes(result.status)
        : result.status !== 'OPERATING' || !result.deployImageName
    )
      throw new Error('지금은 접속할 수 없는 앱입니다. 배포 상태를 확인해 주세요.')
    unavailable = false
    errorKind.value = 'failed'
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
    const hidden = failure instanceof ApiError && failure.status === 404
    if (unavailable || hidden) forget()
    if (hidden) {
      // 삭제된 앱과 공개 범위 밖 앱은 서버가 똑같이 404로 답합니다(앱이 있는지 알려 주지 않음). 즐겨찾기 · 최근 방문에 남은 링크로 와도 같습니다.
      errorKind.value = 'hidden'
      error.value =
        '앱이 삭제되었거나 공개 범위에 들지 않아 지금 계정으로는 열 수 없어요. 즐겨찾기와 최근 방문에서도 보이지 않아요.'
      return
    }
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

function resetShare() {
  clearTimeout(shareTimer)
  shareTimer = undefined
  shareCopied.value = false
  shareNotice.value = ''
}

async function copyShareLink() {
  const url = shareUrl.value
  if (!url) return
  resetShare()
  try {
    await navigator.clipboard.writeText(url)
  } catch {
    // 권한 거절이나 비보안 연결(http)에서는 클립보드를 쓸 수 없어 주소를 직접 고르게 합니다.
    shareFallbackOpen.value = true
    return
  }
  shareCopied.value = true
  shareNotice.value = preview.value
    ? `확인용 앱 주소를 복사했어요. ${PREVIEW_SHARE_NOTE}`
    : '앱 주소를 복사했어요. 포털 없이 앱만 열려요.'
  shareTimer = setTimeout(resetShare, 4_000)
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
  const message = appFrameStatus(
    event,
    frame.value?.contentWindow,
    source.value.origin,
    authServerOrigin(),
  )
  if (message === null) return
  stopFrameTimer()
  const { status } = message
  if (message.loginRequired) {
    // 포털에 로그인해 있으면 앱 쿠키는 iframe 안의 302 왕복으로 받습니다. 중앙 로그인(Entra)이 필요할 때만 여기로 옵니다.
    // Entra는 iframe에 뜨지 않으므로 창 전체를 앱 주소로 옮기고, 로그인 뒤 앱 머리말이 이 화면으로 되돌립니다.
    // 플랫폼 JWT는 iframe이나 URL로 보내지 않습니다.
    try {
      const previous = Number(sessionStorage.getItem(attemptKey.value) || 0)
      if (Date.now() - previous > 120_000) {
        sessionStorage.setItem(attemptKey.value, String(Date.now()))
        const target = new URL(source.value)
        target.searchParams.set(
          PORTAL_RETURN_PARAM,
          `/apps/${props.projectId}/view?environment=${preview.value ? 'preview' : 'live'}`,
        )
        leaving = true
        frameLoading.value = true
        window.location.assign(target.href)
        return
      }
    } catch {
      /* 자동 왕복을 반복하지 않고 직접 열기를 제공합니다. */
    }
  }
  frameLoading.value = false
  if (status === 401) {
    error.value = '앱 로그인을 연결하지 못했어요. 새 탭에서 열어 확인하거나 다시 시도해 주세요.'
  } else {
    denied.value = status === 403
    if (status === 403 || status === 404) forget()
    errorKind.value = status === 403 ? 'denied' : status === 404 ? 'unavailable' : 'failed'
    error.value =
      status === 403
        ? preview.value
          ? '확인용 앱은 담당자와 승인자·관리자만 볼 수 있어요.'
          : '공개 범위에 들지 않아 열 수 없어요. 필요하면 앱 담당 현업자에게 공개 범위에 넣어 달라고 요청해 주세요.'
        : status === 404
          ? '앱이 중지되었거나 아직 배포되지 않았어요.'
          : '앱 서버에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.'
  }
}

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => {
  generation++
  stopFrameTimer()
  clearTimeout(shareTimer)
  window.removeEventListener('message', onMessage)
})
watch(
  () => [props.projectId, route.query.environment],
  () => void load(),
  { immediate: true },
)
</script>

<template>
  <section class="viewer" aria-label="앱 화면">
    <header class="viewer__header">
      <div class="viewer__title">
        <x-skeleton v-if="loading" width="160px" height="24px" />
        <h2 v-else class="viewer__name hp-truncate">
          {{ project?.name || '앱 열기' }}
        </h2>
        <FavoriteToggle
          v-if="project && !denied && !preview && project.status === 'OPERATING'"
          :project-id="project.projectId"
          :name="project.name"
          :favorite="project.favorite"
        />
        <x-badge v-if="preview" color="warning" size="small">확인용</x-badge>
      </div>
      <div class="viewer__actions">
        <!-- 권한이 없으면 앱 정보 · 썸네일도 보여 주지 않습니다(S15P31A406-424). -->
        <x-button
          v-if="project && !denied"
          shape="borderless"
          size="small"
          text="앱 정보"
          @click="openInfo"
        />
        <x-button
          v-if="source && !denied"
          shape="borderless"
          size="small"
          icon="link-external-01"
          text="새 탭에서 열기"
          :href="source.href"
          target="_blank"
        />
        <!-- md 미만에서는 머리줄이 넘치지 않게 아이콘만 보이고, 글자는 화면 읽기 프로그램용으로 남깁니다. -->
        <x-button
          v-if="source && !denied"
          shape="borderless"
          size="small"
          :icon="shareCopied ? 'check' : 'link-01'"
          :title="
            preview
              ? `포털 없이 앱만 열리는 확인용 주소를 복사합니다. ${PREVIEW_SHARE_NOTE}`
              : '포털 없이 앱만 열리는 주소를 복사합니다.'
          "
          @click="copyShareLink"
          ><span class="viewer__share-label sr-only">{{
            shareCopied ? '복사했어요' : '공유 링크'
          }}</span></x-button
        >
        <x-icon-button
          v-if="project"
          shape="borderless"
          size="small"
          icon="refresh-cw-01"
          label="앱 새로고침"
          @click="retry"
        />
      </div>
    </header>
    <p role="status" :class="shareNotice ? 'viewer__notice x-fc--secondary hp-fs--sm' : 'sr-only'">
      {{ shareNotice }}
    </p>
    <div class="viewer__body">
      <div v-if="error" class="viewer__error" data-testid="viewer-notice">
        <NoticeBox
          :tone="
            errorKind === 'failed' ? 'error' : errorKind === 'unavailable' ? 'warning' : 'info'
          "
          :title="NOTICE_TITLES[errorKind]"
        >
          <p>{{ error }}</p>
        </NoticeBox>
        <x-button v-if="blocked" text="앱 스토어로 가기" :to="{ name: 'app-store' }" />
        <x-button v-else text="다시 시도" @click="retry" />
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
        class="viewer__frame"
        @load="onFrameLoad"
      />
      <div
        v-if="loading || (frameLoading && !error)"
        role="status"
        aria-live="polite"
        data-testid="app-loading"
        class="viewer__loading"
      >
        <x-icon icon="loading-01" size="lg" class="x-fc--hint" />
        <p class="x-fc--secondary hp-fs--sm">앱을 여는 중…</p>
      </div>
    </div>
    <AppInfoDialog v-model:open="infoOpen" :app="denied ? null : appInfo" />
    <x-modal v-model:open="shareFallbackOpen" size="small" title="공유 링크">
      <p class="x-fc--tertiary hp-fs--sm">
        자동으로 복사하지 못했어요. 아래 주소를 선택한 뒤 Ctrl+C로 복사해 주세요.
      </p>
      <x-text-field
        :model-value="shareUrl"
        readonly
        aria-label="공유 링크 주소"
        @focus="($event.target as HTMLInputElement).select()"
      />
      <p v-if="preview" class="x-fc--secondary hp-fs--sm">{{ PREVIEW_SHARE_NOTE }}</p>
      <template #action>
        <x-button text="닫기" @click="shareFallbackOpen = false" />
      </template>
    </x-modal>
  </section>
</template>

<style scoped>
.viewer {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}
.viewer__header {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-2xl);
  padding: var(--x-spacing-sm) var(--x-spacing-lg);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  background: var(--x-color-bg-base);
}
.viewer__title,
.viewer__actions {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.viewer__title {
  gap: var(--x-spacing-sm);
}
.viewer__name {
  font-size: 16px;
  font-weight: 600;
  line-height: 24px;
}
.viewer__notice {
  padding: var(--x-spacing-sm) var(--x-spacing-lg);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
}
.viewer__body {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}
.viewer__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-xl);
}
.viewer__frame {
  display: block;
  flex: 1;
  width: 100%;
  min-height: 0;
  border: 0;
  background: var(--x-color-bg-base);
}
.viewer__loading {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-md);
  background: var(--x-color-bg-base);
}

/* md(768px) 미만에서는 공유 링크 글자를 화면 읽기 프로그램용(sr-only)으로만 남기고, 넓으면 보입니다. */
@media (min-width: 768px) {
  .viewer__share-label.sr-only {
    position: static;
    width: auto;
    height: auto;
    margin: 0;
    overflow: visible;
    clip: auto;
    white-space: nowrap;
  }
  .viewer__header,
  .viewer__notice {
    padding-right: var(--x-spacing-xl);
    padding-left: var(--x-spacing-xl);
  }
}
</style>
