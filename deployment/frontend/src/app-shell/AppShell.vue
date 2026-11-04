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
/** 내 정보 아이콘의 이름. 포털 GNB와 같이 「내 정보(이름 · 역할)」로 씁니다. */
const accountLabel = computed(() =>
  session.value ? `내 정보(${session.value.memberName} · ${session.value.roleLabel})` : '내 정보',
)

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
        <GscLogo class="shell__logo" />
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
        <!-- 포털 GNB 오른쪽과 같은 아이콘 버튼(S15P31A406-497). 이름은 aria-label과, 마우스를 올리거나 포커스하면 아래에 뜨는 팝오버(x-tooltip)로 알립니다.
             오른쪽 끝에 몰린 버튼이라 팝오버 오른쪽 끝을 버튼에 맞춰 화면 밖으로 넘치지 않게 합니다. 내 정보는 누를 곳이 없어 정보 표시용으로 둡니다. -->
        <span
          id="shell-account"
          class="shell__item shell__account"
          role="img"
          :aria-label="accountLabel"
          tabindex="0"
        >
          <x-icon icon="user-02" size="sm-md" />
        </span>
        <x-tooltip target-id="shell-account" :content="accountLabel" direction="bottom-end" />
        <button
          id="shell-logout"
          type="button"
          class="shell__item shell__logout"
          aria-label="로그아웃"
          :disabled="busy"
          @click="logout"
        >
          <x-icon icon="log-out-01" size="sm-md" />
        </button>
        <x-tooltip target-id="shell-logout" content="로그아웃" direction="bottom-end" />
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
/* 포털 GNB와 같이 GS 심벌을 바탕 없이 둡니다(S15P31A406-388). */
.shell__logo {
  flex: none;
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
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
/* 오른쪽 아이콘 버튼(내 정보 · 로그아웃): 포털 GNB와 같이 32px 정사각형 · 20px 아이콘 · 4px 간격, 배경 없음(S15P31A406-497). */
.shell__item {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-md);
  height: var(--x-size-base-md);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-color-fg-on-dark);
  font: inherit;
}
.shell__item:hover {
  background: var(--x-color-bg-on-dark-selected);
}
.shell__logout {
  cursor: pointer;
}
.shell__logout:disabled {
  opacity: var(--x-opacity-disabled);
  cursor: not-allowed;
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
@media (min-width: 768px) {
  .shell__header {
    padding: 0 var(--x-spacing-lg-xl) 0 var(--x-spacing-lg);
  }
}
</style>
