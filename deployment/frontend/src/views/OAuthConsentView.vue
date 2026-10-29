<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import type { AiClient } from '@/api/aiConnections'
import { authOrigin, getAiClient } from '@/api/aiConnections'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import GscLogo from '@/components/layout/GscLogo.vue'

// AI 도구 연결 동의(ADR 0020). 인증 서버가 인가 요청을 확인한 뒤 client_id · scope · state를 붙여 이 화면으로 보냅니다.
// 동의하면 같은 사이트의 인증 서버로 폼을 제출하고, 인증 서버가 인가 코드를 도구의 localhost 콜백으로 보냅니다.
const route = useRoute()
const { info } = getSession()

function single(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

const clientId = single(route.query.client_id)
const state = single(route.query.state)
const scopes = single(route.query.scope).split(' ').filter(Boolean)

const client = ref<AiClient | null>(null)
const loadError = ref('')
const submitting = ref<'approve' | 'deny' | null>(null)
const action = ref('')

/** 이름이 Codex · Claude Code가 아니면 서버가 ETC로 분류합니다. */
const known = computed(() => !!client.value && client.value.tool !== 'ETC')
/** 콜백 주소는 등록할 때 이 PC(localhost)만 받으므로, 토큰은 이 PC의 도구에만 갑니다. */
const callbackHost = computed(() => {
  const uri = client.value?.redirectUris[0]
  return uri ? new URL(uri).host : ''
})

onMounted(async () => {
  if (!clientId || !state) {
    loadError.value = '연결 요청 정보가 없습니다. AI 도구에서 다시 연결해 주세요.'
    return
  }
  try {
    action.value = `${authOrigin()}/oauth2/authorize`
    client.value = await getAiClient(clientId)
  } catch (error) {
    loadError.value =
      error instanceof ApiError && error.status === 404
        ? '등록되지 않았거나 정리된 도구입니다. AI 도구에서 다시 연결해 주세요.'
        : '연결 요청을 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.'
  }
})

/** 제출하면 페이지를 떠나므로 다시 누르지 못하게만 막습니다. 거절은 범위 없이 보내 인증 서버가 거절로 처리합니다. */
function submit(kind: 'approve' | 'deny', event: Event) {
  if (submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = kind
}
</script>

<template>
  <main class="consent">
    <section class="consent__card" aria-labelledby="consent-title">
      <header class="consent__header">
        <div class="consent__brand">
          <GscLogo class="consent__logo" />
          <span class="consent__name">GSCode</span>
        </div>
        <h1 id="consent-title" class="consent__title">AI 도구 연결</h1>
        <p class="consent__muted">AI 도구가 내 계정으로 배포 플랫폼 기능을 쓰려고 합니다.</p>
      </header>
      <div class="consent__body">
        <p v-if="loadError" role="alert" class="consent__error">
          {{ loadError }}
        </p>
        <div v-else-if="!client" role="status" class="consent__status">
          <x-icon icon="loading-01" />연결 요청을 확인하고 있습니다
        </div>
        <template v-else>
          <div class="consent__client">
            <span class="consent__avatar"><x-icon icon="cpu-chip-01" size="sm-md" /></span>
            <div class="consent__client-text">
              <p class="consent__client-name hp-truncate" data-testid="client-name">
                {{ client.clientName }}
              </p>
              <p class="consent__small">이 PC({{ callbackHost }})의 도구</p>
            </div>
            <x-badge v-if="!known" color="warning" size="small" class="consent__unknown"
              >확인되지 않은 앱</x-badge
            >
          </div>
          <p v-if="!known" class="consent__warning" data-testid="unknown-warning">
            <x-icon icon="alert-triangle" size="xs" />
            Codex · Claude Code가 아닌 이름입니다. 직접 연결을 시작한 도구가 아니면 거절해 주세요.
          </p>

          <section class="consent__scope">
            <h2 class="consent__subtitle">허용할 내용</h2>
            <ul class="consent__list">
              <li>
                <x-icon icon="check" class="consent__tick" />
                <span
                  >배포 플랫폼 MCP: 내 권한으로 프로젝트 조회 · 등록 · 이관 · 삭제, 확인용 배포와
                  공개 요청</span
                >
              </li>
              <li>
                <x-icon icon="check" class="consent__tick" />
                <span
                  >7일 동안 쓰지 않으면 연결이 끊깁니다. 「AI 도구 연결」에서 언제든 끊을 수
                  있습니다.</span
                >
              </li>
            </ul>
          </section>

          <div v-if="info" class="consent__member">
            <x-icon icon="user-01" />
            <span>{{ info.name }} ({{ info.email }})</span>
          </div>

          <div class="consent__actions">
            <form method="post" :action="action" @submit="submit('deny', $event)">
              <input type="hidden" name="client_id" :value="clientId" />
              <input type="hidden" name="state" :value="state" />
              <x-button
                type="submit"
                :icon="submitting === 'deny' ? 'loading-01' : undefined"
                text="거절"
                class="consent__button"
                :disabled="!!submitting"
              />
            </form>
            <form method="post" :action="action" @submit="submit('approve', $event)">
              <input type="hidden" name="client_id" :value="clientId" />
              <input type="hidden" name="state" :value="state" />
              <input
                v-for="scope in scopes"
                :key="scope"
                type="hidden"
                name="scope"
                :value="scope"
              />
              <x-button
                type="submit"
                shape="solid"
                color="primary"
                :icon="submitting === 'approve' ? 'loading-01' : undefined"
                text="동의하고 연결"
                class="consent__button"
                :disabled="!!submitting"
              />
            </form>
          </div>
        </template>
      </div>
    </section>
  </main>
</template>

<style scoped>
.consent {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100svh;
  padding: var(--x-spacing-5xl) var(--x-spacing-lg-xl);
  background: var(--x-color-bg-page);
}
.consent__card {
  width: 100%;
  max-width: 480px;
  overflow: hidden;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.consent__header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-3xl) var(--x-spacing-3xl) var(--x-spacing-xl);
  border-bottom: var(--x-border-width-lg) solid var(--x-color-border-primary);
}
.consent__brand {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  margin-bottom: var(--x-spacing-md);
}
.consent__logo {
  width: var(--x-size-base-md);
  height: var(--x-size-base-md);
}
.consent__name {
  color: var(--x-color-fg-primary);
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
}
.consent__title {
  font-size: 20px;
  font-weight: 600;
  line-height: 28px;
}
.consent__muted {
  color: var(--x-color-fg-secondary);
}
.consent__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg-xl);
  padding: var(--x-spacing-3xl);
}
.consent__error {
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.consent__status {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg) 0;
  color: var(--x-color-fg-secondary);
}
.consent__client {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-primary-tint);
}
.consent__avatar {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-lg);
  height: var(--x-size-base-lg);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-primary);
}
.consent__client-text {
  min-width: 0;
}
.consent__client-name {
  font-weight: 600;
}
.consent__small {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.consent__unknown {
  margin-left: auto;
}
.consent__warning {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.consent__warning .x-icon {
  margin-top: var(--x-spacing-2xs);
  color: var(--x-color-badge-warning-fg);
}
.consent__scope {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.consent__subtitle {
  font-size: 13px;
  font-weight: 600;
}
.consent__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.consent__list li {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.consent__tick {
  margin-top: var(--x-spacing-2xs);
  color: var(--x-color-fg-primary);
}
.consent__member {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
}
.consent__actions {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-sm);
}
.consent__button {
  width: 100%;
  height: var(--x-size-base-lg);
}
</style>
