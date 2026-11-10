<script setup lang="ts">
import { onMounted, ref } from 'vue'
import type { AiConnection } from '@/api/aiConnections'
import { AI_TOOL_LABELS, disconnectAiConnection, listAiConnections } from '@/api/aiConnections'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'

// SET-01 내 설정 > AI 도구 연결(ADR 0020). 발급한 토큰 대신 연결된 도구 목록과 연결 해제만 둡니다.
const connections = ref<AiConnection[] | null>(null)
const loadError = ref('')
const disconnecting = ref<string | null>(null)
const actionError = ref('')

/** 같은 도구의 연결을 구분하도록 에이전트 식별자의 끝 8자리만 보여 줍니다. */
function shortClientId(clientId: string): string {
  return clientId.slice(-8)
}

async function load() {
  loadError.value = ''
  try {
    connections.value = await listAiConnections()
  } catch {
    loadError.value = '연결 목록을 불러오지 못했습니다. 다시 시도해 주세요.'
  }
}

async function disconnect(connection: AiConnection) {
  if (disconnecting.value) return
  actionError.value = ''
  disconnecting.value = connection.connectionId
  try {
    await disconnectAiConnection(connection.connectionId)
  } catch (error) {
    // 이미 끊긴 연결(404)은 목록에서만 빼면 됩니다.
    if (!(error instanceof ApiError && error.status === 404)) {
      actionError.value = '연결을 끊지 못했습니다. 다시 시도해 주세요.'
      return
    }
  } finally {
    disconnecting.value = null
  }
  connections.value =
    connections.value?.filter((item) => item.connectionId !== connection.connectionId) ?? null
}

onMounted(load)
</script>

<template>
  <PageHeader title="AI 도구 연결" data-onboarding="ai-connections" />
  <SectionCard title="연결된 도구" data-onboarding="connection-list">
    <p class="ai-connections__guide">
      Codex · Claude Code에서 배포 플랫폼 기능을 쓰면 브라우저에서 연결 동의를 받습니다. 토큰은
      도구가 스스로 보관·갱신하며, 7일 동안 쓰지 않은 연결은 자동으로 정리됩니다.
    </p>
    <p v-if="loadError" role="alert" class="ai-connections__load-error">
      {{ loadError }}
      <x-button size="small" text="다시 시도" @click="load" />
    </p>
    <LoadingRegion v-else-if="!connections" label="연결 목록을 불러오는 중">
      <ul class="ai-connections__list">
        <li v-for="row in 2" :key="row" class="ai-connections__item">
          <x-skeleton width="20px" height="20px" shape="circle" />
          <div class="ai-connections__body">
            <x-skeleton width="128px" height="20px" />
            <x-skeleton width="256px" />
          </div>
          <x-skeleton width="96px" height="28px" />
        </li>
      </ul>
    </LoadingRegion>
    <p v-else-if="connections.length === 0" class="ai-connections__empty">
      연결된 AI 도구가 없습니다.
    </p>
    <ul v-else class="ai-connections__list" aria-label="연결된 AI 도구">
      <li
        v-for="connection in connections"
        :key="connection.connectionId"
        class="ai-connections__item"
      >
        <x-icon icon="cpu-chip-01" size="sm-md" class="ai-connections__icon" />
        <div class="ai-connections__body">
          <p class="ai-connections__name">
            <span class="hp-truncate">{{ AI_TOOL_LABELS[connection.tool] }}</span>
            <x-badge v-if="connection.tool === 'ETC'" color="warning" size="small"
              >확인되지 않은 앱</x-badge
            >
          </p>
          <dl class="ai-connections__meta">
            <div>
              <dt>식별자</dt>
              <dd :title="connection.clientId">
                {{ shortClientId(connection.clientId) }}
              </dd>
            </div>
            <div>
              <dt>연결</dt>
              <dd>{{ formatDateTime(connection.connectedAt) }}</dd>
            </div>
            <div>
              <dt>마지막 사용</dt>
              <dd>{{ formatDateTime(connection.lastUsedAt) }}</dd>
            </div>
            <div>
              <dt>정리 예정</dt>
              <dd>{{ formatDateTime(connection.expiresAt) }}</dd>
            </div>
          </dl>
        </div>
        <x-button
          size="small"
          :icon="disconnecting === connection.connectionId ? 'loading-01' : 'link-broken-01'"
          text="연결 해제"
          :disabled="disconnecting !== null"
          @click="disconnect(connection)"
        />
      </li>
    </ul>
    <p v-if="actionError" role="alert" class="ai-connections__error">
      {{ actionError }}
    </p>
  </SectionCard>
</template>

<style scoped>
.ai-connections__guide {
  color: var(--x-color-fg-secondary);
}
.ai-connections__load-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-error);
}
.ai-connections__empty {
  padding: var(--x-spacing-xl);
  border: var(--x-border-width-md) dashed var(--x-color-border-divider);
  border-radius: var(--x-radius-lg);
  color: var(--x-color-fg-secondary);
  text-align: center;
}
.ai-connections__list {
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.ai-connections__item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-lg);
  padding: var(--x-spacing-lg);
}
.ai-connections__item + .ai-connections__item {
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.ai-connections__icon {
  color: var(--x-color-fg-primary);
}
.ai-connections__body {
  display: flex;
  flex: 1 1 0%;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.ai-connections__name {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  font-weight: 600;
}
.ai-connections__meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-xs) var(--x-spacing-lg);
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.ai-connections__meta > div {
  display: flex;
  gap: var(--x-spacing-xs);
}
.ai-connections__meta dd {
  font-variant-numeric: tabular-nums;
}
.ai-connections__error {
  color: var(--x-color-fg-error);
}
</style>
