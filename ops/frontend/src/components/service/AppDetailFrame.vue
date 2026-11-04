<script setup lang="ts">
// 서비스 상세의 「앱 상세」 탭(S15P31A406-497). 배포 포털의 앱 상세를 메뉴 · 헤더 없는 embed 주소로 iframe에 엽니다.
// 포털과 운영 관리는 같은 사이트(gscode.co.kr)라 iframe 안에서도 같은 로그인 세션을 씁니다.
import { computed, onBeforeUnmount, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { portalPageUrl } from '@/auth/account'

/** 포털이 앱을 지웠다고 알릴 때의 메시지 종류입니다. 포털 router/embed.ts와 같은 값입니다. */
const APP_DELETED_MESSAGE = 'gscode:app-deleted'

const props = defineProps<{ projectId: number; appName: string }>()

const router = useRouter()
const src = computed(() => portalPageUrl(`/embed/apps/${props.projectId}`))
const portalOrigin = computed(() => (src.value ? new URL(src.value).origin : null))

// 포털 앱 상세에서 앱을 지우면 이 서비스 상세를 볼 일이 없으므로 운영 현황으로 돌아갑니다.
function onMessage(event: MessageEvent) {
  if (event.origin !== portalOrigin.value) return
  const data: unknown = event.data
  if (
    typeof data === 'object' &&
    data !== null &&
    'type' in data &&
    data.type === APP_DELETED_MESSAGE &&
    'projectId' in data &&
    data.projectId === props.projectId
  ) {
    void router.push({ name: 'service-list' })
  }
}

onMounted(() => window.addEventListener('message', onMessage))
onBeforeUnmount(() => window.removeEventListener('message', onMessage))
</script>

<template>
  <iframe v-if="src" :src="src" :title="`${appName} 앱 상세`" class="app-detail-frame" />
  <p v-else class="x-fc--secondary" role="status">
    배포 포털 주소(VITE_PORTAL_URL)가 없어 앱 상세를 보여 줄 수 없습니다.
  </p>
</template>

<style scoped>
/* 포털 대화상자(수정 · 삭제 등)가 iframe 안 화면 가운데에 뜨도록 높이를 창 높이에 맞추고 안에서 스크롤합니다. */
.app-detail-frame {
  display: block;
  width: 100%;
  height: calc(100dvh - 160px);
  min-height: 640px;
  border: 0;
}
</style>
