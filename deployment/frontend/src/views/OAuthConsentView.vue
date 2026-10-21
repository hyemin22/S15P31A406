<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { BotIcon, CheckIcon, LoaderCircle, ShieldAlertIcon, UserRound } from '@lucide/vue'
import type { AiClient } from '@/api/aiConnections'
import { authOrigin, getAiClient } from '@/api/aiConnections'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'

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
  <main class="flex min-h-svh items-center justify-center bg-background px-5 py-12">
    <section
      class="w-full max-w-[480px] overflow-hidden rounded-xl border bg-card shadow-sm"
      aria-labelledby="consent-title"
    >
      <header class="px-8 pt-8 pb-6">
        <div class="mb-6 flex items-center gap-3">
          <span
            class="flex size-9 items-center justify-center rounded-lg bg-primary text-sm font-bold text-primary-foreground"
            >GS</span
          >
          <span class="text-lg font-bold tracking-tight text-primary">GSCode</span>
        </div>
        <h1 id="consent-title" class="text-2xl font-bold tracking-tight">AI 도구 연결</h1>
        <p class="mt-2 text-sm text-muted-foreground">
          AI 도구가 내 계정으로 배포 플랫폼 기능을 쓰려고 합니다.
        </p>
      </header>
      <div
        class="h-[3px] bg-[linear-gradient(90deg,#E35205,#e7b900,#00A651,#008C95,#005EB8)]"
        aria-hidden="true"
      />
      <div class="p-8">
        <p
          v-if="loadError"
          role="alert"
          class="rounded-lg border border-destructive/20 bg-destructive/5 p-3 text-sm leading-relaxed text-destructive"
        >
          {{ loadError }}
        </p>
        <div
          v-else-if="!client"
          role="status"
          class="flex items-center justify-center gap-2 py-4 text-sm text-muted-foreground"
        >
          <LoaderCircle class="size-4 animate-spin" aria-hidden="true" />연결 요청을 확인하고
          있습니다
        </div>
        <template v-else>
          <div class="flex items-center gap-3 rounded-lg bg-brand-soft p-4">
            <div class="flex size-10 items-center justify-center rounded-full bg-card text-brand">
              <BotIcon class="size-5" aria-hidden="true" />
            </div>
            <div class="min-w-0">
              <p class="truncate font-semibold" data-testid="client-name">
                {{ client.clientName }}
              </p>
              <p class="mt-0.5 text-xs text-muted-foreground">이 PC({{ callbackHost }})의 도구</p>
            </div>
            <Badge v-if="!known" variant="outline" class="ml-auto shrink-0 text-amber-700">
              확인되지 않은 앱
            </Badge>
          </div>
          <p
            v-if="!known"
            class="mt-3 flex gap-2 text-xs leading-relaxed text-muted-foreground"
            data-testid="unknown-warning"
          >
            <ShieldAlertIcon class="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
            Codex · Claude Code가 아닌 이름입니다. 직접 연결을 시작한 도구가 아니면 거절해 주세요.
          </p>

          <h2 class="mt-6 text-sm font-semibold">허용할 내용</h2>
          <ul class="mt-2 space-y-2 text-sm">
            <li class="flex gap-2">
              <CheckIcon class="mt-0.5 size-4 shrink-0 text-brand" aria-hidden="true" />
              <span
                >배포 플랫폼 MCP: 내 권한으로 프로젝트 조회 · 등록 · 이관 · 삭제, 확인용 배포와 공개
                요청</span
              >
            </li>
            <li class="flex gap-2">
              <CheckIcon class="mt-0.5 size-4 shrink-0 text-brand" aria-hidden="true" />
              <span
                >7일 동안 쓰지 않으면 연결이 끊깁니다. 「AI 도구 연결」에서 언제든 끊을 수
                있습니다.</span
              >
            </li>
          </ul>

          <div v-if="info" class="mt-6 flex items-center gap-2 text-sm text-muted-foreground">
            <UserRound class="size-4" aria-hidden="true" />
            <span>{{ info.name }} ({{ info.email }})</span>
          </div>

          <div class="mt-7 grid grid-cols-2 gap-2">
            <form method="post" :action="action" @submit="submit('deny', $event)">
              <input type="hidden" name="client_id" :value="clientId" />
              <input type="hidden" name="state" :value="state" />
              <Button type="submit" variant="outline" class="h-11 w-full" :disabled="!!submitting">
                <LoaderCircle
                  v-if="submitting === 'deny'"
                  class="size-4 animate-spin"
                  aria-hidden="true"
                />거절
              </Button>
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
              <Button type="submit" class="h-11 w-full" :disabled="!!submitting">
                <LoaderCircle
                  v-if="submitting === 'approve'"
                  class="size-4 animate-spin"
                  aria-hidden="true"
                />동의하고 연결
              </Button>
            </form>
          </div>
        </template>
      </div>
    </section>
  </main>
</template>
