<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watchEffect } from 'vue'
import GscLogo from '@/components/layout/GscLogo.vue'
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
  <div class="shell">
    <!-- 포털 GNB와 같은 톤: 48px primary 배경, 흰 글자 -->
    <header class="shell__header">
      <component
        :is="session?.homeUrl ? 'a' : 'span'"
        :href="session?.homeUrl ?? undefined"
        class="shell__brand"
      >
        <span class="shell__logo"><GscLogo class="shell__logo-image" /></span>
        <span class="shell__name">GSCode</span>
      </component>
      <div class="shell__app">
        <span v-if="session" class="shell__app-name" data-testid="app-name">{{
          session.appName
        }}</span>
        <x-badge
          v-if="preview"
          color="warning"
          size="small"
          class="shell__preview"
          data-testid="preview-badge"
          >Preview</x-badge
        >
      </div>
      <div v-if="session" class="shell__end">
        <div class="shell__member">
          <span class="shell__avatar"><x-icon icon="user-01" /></span>
          <span class="shell__who"
            ><span class="shell__member-name">{{ session.memberName }}</span
            ><span class="shell__role">{{ session.roleLabel }}</span></span
          >
        </div>
        <x-button
          shape="borderless"
          icon="log-out-01"
          class="shell__logout"
          aria-label="로그아웃"
          :disabled="busy"
          @click="logout"
          ><span class="shell__logout-text">로그아웃</span></x-button
        >
      </div>
    </header>
    <p v-if="error" role="alert" class="shell__error">
      {{ error }}
    </p>
    <iframe
      v-if="!framed"
      ref="frame"
      :src="source"
      :title="session?.appName ?? '앱 화면'"
      allow="clipboard-read; clipboard-write; fullscreen"
      allowfullscreen
      class="shell__frame"
    ></iframe>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  flex-direction: column;
  height: 100dvh;
}
.shell__header {
  position: relative;
  z-index: 20;
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-md);
  height: var(--x-size-gnb-height);
  padding: 0 var(--x-spacing-md);
  background: var(--x-color-bg-gnb);
  color: var(--x-color-fg-on-dark);
}
.shell__brand {
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
/* GS 심벌은 색이 있는 그림이라 primary 배경 위에 흰 바탕을 깔아 둡니다(포털 GNB와 같음). */
.shell__logo {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
}
.shell__logo-image {
  width: var(--x-size-base-xs-sm);
  height: var(--x-size-base-xs-sm);
}
.shell__name {
  font-size: 15px;
  font-weight: 600;
  line-height: 24px;
}
.shell__app {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.shell__app-name {
  min-width: 0;
  overflow: hidden;
  padding-left: var(--x-spacing-md);
  border-left: var(--x-border-width-md) solid var(--x-color-fg-on-dark-tertiary);
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.shell__preview {
  flex-shrink: 0;
}
.shell__end {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
  margin-left: auto;
}
.shell__member {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  padding: 0 var(--x-spacing-xs);
}
.shell__avatar {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-sm);
  height: var(--x-size-base-sm);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-on-dark-selected);
}
.shell__who {
  display: none;
  flex-direction: column;
  min-width: 0;
}
.shell__member-name {
  overflow: hidden;
  font-size: 13px;
  font-weight: 600;
  line-height: 16px;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.shell__role {
  color: var(--x-color-fg-on-dark-secondary);
  font-size: 12px;
  line-height: 14px;
  white-space: nowrap;
}
.shell__logout:not(.x-button--disabled) {
  --x-button-fg: var(--x-color-fg-on-dark);
}
.shell__logout:not(.x-button--disabled):hover {
  --x-button-bg: var(--x-color-bg-on-dark-selected);
}
.shell__logout.x-button--disabled {
  --x-button-fg: var(--x-color-fg-on-dark-tertiary);
}
.shell__logout-text {
  display: none;
}
.shell__error {
  flex: none;
  padding: var(--x-spacing-sm) var(--x-spacing-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.shell__frame {
  display: block;
  flex: 1 1 0%;
  width: 100%;
  min-height: 0;
  border: 0;
  background: var(--x-color-bg-base);
}
@media (min-width: 640px) {
  .shell__who {
    display: flex;
  }
  .shell__logout-text {
    display: inline;
  }
}
@media (min-width: 768px) {
  .shell__header {
    padding: 0 var(--x-spacing-lg-xl) 0 var(--x-spacing-lg);
  }
}
</style>
