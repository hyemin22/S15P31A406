<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watchEffect } from 'vue'
import { LogOut, UserRound } from '@lucide/vue'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import {
  followFrame,
  frameSource,
  isPreviewHost,
  loadSession,
  portalReturnUrl,
  logout as endSession,
  requestedTitle,
  tabTitle,
  type ShellSession,
} from './shell'

// 이 화면이 다른 프레임 안에서 열리면 앱을 다시 넣지 않습니다(머리말이 겹겹이 쌓이지 않게).
const framed = window.top !== window.self
const source = frameSource(window.location)
const frame = ref<HTMLIFrameElement>()
const session = ref<ShellSession | null>(null)
/** 앱이 postMessage로 요청한 제목. null이면 앱 이름입니다. */
const requested = ref<string | null>(null)
const busy = ref(false)
const error = ref('')
// 확인용(개발) 주소에서만 Preview 배지와 탭 제목의 (Preview)를 붙입니다. 인증 서버가 알려 준 주소 종류가 먼저이고, 없으면 호스트 이름으로 봅니다.
const preview = computed(() => session.value?.preview ?? isPreviewHost(window.location.hostname))

watchEffect(() => {
  document.title = tabTitle(requested.value || session.value?.appName, preview.value)
})

function onMessage(event: MessageEvent) {
  const title = requestedTitle(event, frame.value?.contentWindow, window.location.origin)
  if (title !== null) requested.value = title || null
}

let stopFollowing = () => {}
onMounted(async () => {
  window.addEventListener('message', onMessage)
  if (frame.value) stopFollowing = followFrame(frame.value)
  session.value = await loadSession()
  if (!framed) {
    const target = portalReturnUrl(window.location, session.value)
    if (target) window.location.replace(target)
  }
})
onBeforeUnmount(() => {
  window.removeEventListener('message', onMessage)
  stopFollowing()
})

async function logout() {
  busy.value = true
  error.value = ''
  try {
    await endSession()
    window.location.replace(session.value?.homeUrl ?? '/')
  } catch (cause) {
    error.value =
      cause instanceof Error ? cause.message : '로그아웃하지 못했습니다. 다시 시도해 주세요.'
    busy.value = false
  }
}
</script>

<template>
  <div class="flex h-dvh flex-col">
    <header
      class="border-gs-gradient relative z-20 flex h-14 flex-none items-center gap-4 bg-card px-3 md:h-[59px] md:pr-6 md:pl-5"
    >
      <component
        :is="session?.homeUrl ? 'a' : 'span'"
        :href="session?.homeUrl ?? undefined"
        class="flex min-w-0 flex-none items-center gap-2.5 text-foreground"
      >
        <span
          class="grid size-8 flex-none place-items-center rounded-lg bg-primary text-xs font-bold text-primary-foreground"
          aria-hidden="true"
        >
          GS
        </span>
        <span class="text-[17px] leading-6 font-bold text-primary">GSCode</span>
      </component>
      <div class="flex min-w-0 items-center gap-2">
        <span
          v-if="session"
          class="min-w-0 truncate border-l pl-2.5 text-sm font-semibold text-foreground"
          data-testid="app-name"
          >{{ session.appName }}</span
        >
        <Badge
          v-if="preview"
          class="shrink-0 bg-warning-soft text-warning-soft-foreground"
          data-testid="preview-badge"
          >Preview</Badge
        >
      </div>
      <div v-if="session" class="ml-auto flex min-w-0 items-center gap-3">
        <div class="flex min-w-0 items-center gap-2 p-1">
          <span class="grid size-8 shrink-0 place-items-center rounded-lg bg-brand-soft text-brand"
            ><UserRound class="size-4" aria-hidden="true"
          /></span>
          <span class="hidden min-w-0 text-sm sm:block"
            ><span class="block truncate font-semibold">{{ session.memberName }}</span
            ><span class="block text-xs text-muted-foreground">{{ session.roleLabel }}</span></span
          >
        </div>
        <Button variant="ghost" size="sm" aria-label="로그아웃" :disabled="busy" @click="logout"
          ><LogOut aria-hidden="true" /><span class="hidden sm:inline">로그아웃</span></Button
        >
      </div>
    </header>
    <p
      v-if="error"
      role="alert"
      class="flex-none border-b border-destructive/20 bg-destructive/5 px-4 py-2 text-sm text-destructive"
    >
      {{ error }}
    </p>
    <iframe
      v-if="!framed"
      ref="frame"
      :src="source"
      :title="session?.appName ?? '앱 화면'"
      allow="clipboard-read; clipboard-write; fullscreen"
      allowfullscreen
      class="block w-full min-h-0 flex-1 border-0 bg-background"
    ></iframe>
  </div>
</template>
