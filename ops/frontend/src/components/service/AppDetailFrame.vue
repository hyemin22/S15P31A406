<script setup lang="ts">
// 서비스 상세의 「앱 상세」 탭(S15P31A406-497). 배포 포털의 앱 상세를 메뉴 · 헤더 없는 embed 주소로 iframe에 엽니다.
// 포털과 운영 관리는 같은 사이트(gscode.co.kr)라 iframe 안에서도 같은 로그인 세션을 씁니다.
// iframe 높이는 포털이 알려 준 문서 높이에 맞춰 iframe 안에 스크롤을 두지 않고 페이지 전체로 스크롤합니다.
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { portalPageUrl } from '@/auth/account'

/** 포털이 앱을 지웠다고 알릴 때의 메시지 종류입니다. 포털 router/embed.ts와 같은 값입니다. */
const APP_DELETED_MESSAGE = 'gscode:app-deleted'
/** 포털이 embed 화면의 문서 높이를 알릴 때의 메시지 종류입니다. 포털 router/embed.ts와 같은 값입니다. */
const EMBED_HEIGHT_MESSAGE = 'gscode:embed-height'
/** iframe 안에서 지금 보이는 영역을 포털에 알릴 때의 메시지 종류입니다. 포털 router/embed.ts가 같은 값을 받습니다. */
const EMBED_VIEWPORT_MESSAGE = 'gscode:embed-viewport'

const props = defineProps<{ projectId: number; appName: string }>()

const router = useRouter()
const src = computed(() => portalPageUrl(`/embed/apps/${props.projectId}`))
const portalOrigin = computed(() => (src.value ? new URL(src.value).origin : null))
const frame = ref<HTMLIFrameElement | null>(null)
/** 포털이 알려 준 문서 높이(px). 알려 주기 전에는 창 높이 정도의 기본 높이를 씁니다. */
const contentHeight = ref<number | null>(null)
const frameStyle = computed(() =>
  contentHeight.value === null ? undefined : { height: `${contentHeight.value}px`, minHeight: '0' },
)

function messageOf(data: unknown, type: string): Record<string, unknown> | null {
  return typeof data === 'object' && data !== null && 'type' in data && data.type === type
    ? (data as Record<string, unknown>)
    : null
}

function onMessage(event: MessageEvent) {
  if (event.origin !== portalOrigin.value) return
  // 포털 앱 상세에서 앱을 지우면 이 서비스 상세를 볼 일이 없으므로 운영 현황으로 돌아갑니다.
  const deleted = messageOf(event.data, APP_DELETED_MESSAGE)
  if (deleted && deleted.projectId === props.projectId) {
    void router.push({ name: 'service-list' })
    return
  }
  const resized = messageOf(event.data, EMBED_HEIGHT_MESSAGE)
  if (
    resized &&
    resized.projectId === props.projectId &&
    typeof resized.height === 'number' &&
    Number.isFinite(resized.height) &&
    resized.height > 0
  ) {
    contentHeight.value = Math.ceil(resized.height)
  }
}

/**
 * iframe 안에서 지금 사용자 눈에 보이는 영역(iframe 기준 top · height)을 포털에 알립니다.
 * 포털은 대화상자를 iframe 한가운데가 아니라 이 영역 가운데에 띄웁니다.
 */
function sendViewport() {
  const target = frame.value?.contentWindow
  if (!target || !portalOrigin.value || !frame.value) return
  const rect = frame.value.getBoundingClientRect()
  const top = Math.max(0, -rect.top)
  const height = Math.min(rect.bottom, window.innerHeight) - Math.max(rect.top, 0)
  if (height <= 0) return
  target.postMessage({ type: EMBED_VIEWPORT_MESSAGE, top, height }, portalOrigin.value)
}

watch(contentHeight, () => void nextTick(sendViewport))

onMounted(() => {
  window.addEventListener('message', onMessage)
  window.addEventListener('scroll', sendViewport, { passive: true })
  window.addEventListener('resize', sendViewport)
})
onBeforeUnmount(() => {
  window.removeEventListener('message', onMessage)
  window.removeEventListener('scroll', sendViewport)
  window.removeEventListener('resize', sendViewport)
})
</script>

<template>
  <iframe
    v-if="src"
    ref="frame"
    :src="src"
    :title="`${appName} 앱 상세`"
    class="app-detail-frame"
    :style="frameStyle"
    @load="sendViewport"
  />
  <p v-else class="x-fc--secondary" role="status">
    배포 포털 주소(VITE_PORTAL_URL)가 없어 앱 상세를 보여 줄 수 없습니다.
  </p>
</template>

<style scoped>
/* 포털이 문서 높이를 알려 주기 전의 기본 높이입니다. 알려 주면 그 높이로 바꿉니다. */
.app-detail-frame {
  display: block;
  width: 100%;
  height: calc(100dvh - 160px);
  min-height: 640px;
  border: 0;
}
</style>
