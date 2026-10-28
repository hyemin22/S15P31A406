<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { BotIcon, LoaderCircle, UnplugIcon } from '@lucide/vue'
import type { AiConnection } from '@/api/aiConnections'
import { AI_TOOL_LABELS, disconnectAiConnection, listAiConnections } from '@/api/aiConnections'
import { ApiError } from '@/api/http'
import { formatDateTime } from '@/lib/format'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import { Skeleton } from '@/components/ui/skeleton'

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
  <div class="flex flex-col gap-6">
    <PageHeader title="AI 도구 연결" />
    <SectionCard title="연결된 도구">
      <p class="text-caption text-muted-foreground">
        Codex · Claude Code에서 배포 플랫폼 기능을 쓰면 브라우저에서 연결 동의를 받습니다. 토큰은
        도구가 스스로 보관·갱신하며, 7일 동안 쓰지 않은 연결은 자동으로 정리됩니다.
      </p>
      <p
        v-if="loadError"
        role="alert"
        class="flex items-center justify-between gap-2 text-caption text-destructive"
      >
        {{ loadError }}
        <Button variant="outline" size="sm" @click="load">다시 시도</Button>
      </p>
      <LoadingRegion v-else-if="!connections" label="연결 목록을 불러오는 중">
        <ul class="divide-y rounded-lg border">
          <li v-for="row in 2" :key="row" class="flex items-center gap-4 p-4">
            <Skeleton class="size-5 rounded-full" />
            <div class="flex min-w-0 flex-1 flex-col gap-2">
              <Skeleton class="h-5 w-32" />
              <Skeleton class="h-4 w-64 max-w-full" />
            </div>
            <Skeleton class="h-8 w-24" />
          </li>
        </ul>
      </LoadingRegion>
      <p
        v-else-if="connections.length === 0"
        class="rounded-lg border border-dashed p-6 text-center text-caption text-muted-foreground"
      >
        연결된 AI 도구가 없습니다.
      </p>
      <ul v-else class="divide-y rounded-lg border" aria-label="연결된 AI 도구">
        <li
          v-for="connection in connections"
          :key="connection.connectionId"
          class="flex flex-wrap items-center gap-4 p-4"
        >
          <BotIcon class="size-5 text-brand" aria-hidden="true" />
          <div class="min-w-0 flex-1">
            <p class="flex items-center gap-2 font-semibold">
              <span class="truncate">{{ AI_TOOL_LABELS[connection.tool] }}</span>
              <Badge v-if="connection.tool === 'ETC'" variant="outline" class="text-amber-700"
                >확인되지 않은 앱</Badge
              >
            </p>
            <dl class="mt-1 flex flex-wrap gap-x-4 gap-y-1 text-caption text-muted-foreground">
              <div class="flex gap-1">
                <dt>식별자</dt>
                <dd class="font-mono" :title="connection.clientId">
                  {{ shortClientId(connection.clientId) }}
                </dd>
              </div>
              <div class="flex gap-1">
                <dt>연결</dt>
                <dd>{{ formatDateTime(connection.connectedAt) }}</dd>
              </div>
              <div class="flex gap-1">
                <dt>마지막 사용</dt>
                <dd>{{ formatDateTime(connection.lastUsedAt) }}</dd>
              </div>
              <div class="flex gap-1">
                <dt>정리 예정</dt>
                <dd>{{ formatDateTime(connection.expiresAt) }}</dd>
              </div>
            </dl>
          </div>
          <Button
            variant="outline"
            size="sm"
            :disabled="disconnecting !== null"
            @click="disconnect(connection)"
          >
            <LoaderCircle
              v-if="disconnecting === connection.connectionId"
              class="size-4 animate-spin"
              aria-hidden="true"
            /><UnplugIcon v-else class="size-4" aria-hidden="true" />연결 해제
          </Button>
        </li>
      </ul>
      <p v-if="actionError" role="alert" class="text-caption text-destructive">
        {{ actionError }}
      </p>
    </SectionCard>
  </div>
</template>
