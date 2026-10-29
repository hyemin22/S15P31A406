<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowRight,
  Check,
  Grid2X2,
  LayoutDashboard,
  LoaderCircle,
  LogOut,
  ServerCog,
  ShieldCheck,
  UserRound,
} from '@lucide/vue'
import { Button } from '@/components/ui/button'
import DestinationCard from '@/components/common/DestinationCard.vue'
import { getSession } from '@/auth/runtime'
import type { IdentityProvider } from '@/auth/session'

const session = getSession()
const router = useRouter()
const route = useRoute()
const { info, busy, loggingOut, error, notice, initialized } = session
// 켜진 Entra 등록 정보만 버튼으로 보여 줍니다. 목록을 못 받으면 인증 서버가 고르게 하는 기본 버튼 하나를 둡니다.
const providers = ref<IdentityProvider[] | null>(null)
const loginOptions = computed<(IdentityProvider | undefined)[]>(() =>
  providers.value?.length ? providers.value : [undefined],
)
const loginLabels: Record<IdentityProvider, string> = {
  CORP: '회사 계정으로 로그인',
  DEV: '개발용 계정으로 로그인',
}
const accountLabels: Record<IdentityProvider, string> = {
  CORP: 'Microsoft 회사 계정',
  DEV: 'Microsoft 개발용 계정',
}
const accountLabel = computed(() =>
  info.value?.identityProvider ? accountLabels[info.value.identityProvider] : 'Microsoft 계정',
)
// 앱 로그인 중 두 방식 가운데 고르러 왔다면 인증 서버가 넘긴 appState를 그대로 돌려줍니다.
const appState = computed(() => {
  const value = route.query.appState
  return typeof value === 'string' && /^[a-f0-9]{64}$/.test(value) ? value : undefined
})
watch(
  () => initialized.value && !info.value,
  async (loggedOut) => {
    if (loggedOut && !providers.value) providers.value = await session.providers()
  },
  { immediate: true },
)
const roleLabels: Record<string, string> = {
  DEVELOPER: '현업 개발자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}
// 운영 관리 화면은 다른 앱이라 같은 탭에서 주소로 옮겨 갑니다. 관리자에게만, 주소가 있을 때만 보여 줍니다.
const opsUrl = import.meta.env.VITE_OPS_URL || ''
const showOps = computed(() => info.value?.roles.includes('ADMIN') === true && opsUrl !== '')
const roles = computed(() => info.value?.roles.map((role) => roleLabels[role] || role).join(', '))
const expiresAt = computed(() =>
  info.value ? new Date(info.value.expiresAt).toLocaleTimeString('ko-KR') : '',
)
onMounted(() => void session.ensure())
async function logout() {
  await session.logout()
  if (!info.value) await router.replace('/login')
}
</script>

<template>
  <main class="flex min-h-svh items-center justify-center bg-background px-5 py-12">
    <section
      class="w-full max-w-[440px] overflow-hidden rounded-xl border bg-card shadow-sm"
      aria-labelledby="page-title"
      :aria-busy="busy"
    >
      <header class="px-8 pb-7 pt-8">
        <div class="mb-6 flex items-center gap-3">
          <span
            class="flex size-9 items-center justify-center rounded-lg bg-primary text-sm font-bold text-primary-foreground"
            >GS</span
          >
          <span class="text-lg font-bold tracking-tight text-primary">GSCode</span>
          <span class="h-5 border-l" aria-hidden="true" />
          <span class="text-xs text-muted-foreground">GS칼텍스 개발 플랫폼</span>
        </div>
        <h1 id="page-title" class="text-2xl font-bold tracking-tight">
          {{ info ? '로그인되었습니다' : '개발 · 배포 · 운영 플랫폼' }}
        </h1>
        <p v-if="info" class="mt-2 text-sm text-muted-foreground">
          {{ accountLabel }}으로 안전하게 연결되었습니다.
        </p>
      </header>
      <div
        class="h-[3px] bg-[linear-gradient(90deg,#E35205,#e7b900,#00A651,#008C95,#005EB8)]"
        aria-hidden="true"
      />
      <div class="p-8">
        <div
          v-if="busy && !info"
          role="status"
          class="flex items-center justify-center gap-2 py-4 text-sm text-muted-foreground"
        >
          <LoaderCircle class="size-4 animate-spin" aria-hidden="true" />로그인 상태를 확인하고
          있습니다
        </div>
        <template v-else-if="info">
          <div class="mb-6 flex items-center gap-3 rounded-lg bg-brand-soft p-4">
            <div class="flex size-10 items-center justify-center rounded-full bg-card text-brand">
              <UserRound class="size-5" aria-hidden="true" />
            </div>
            <div>
              <p class="font-semibold">{{ info.name }}</p>
              <p class="mt-0.5 text-sm text-brand">{{ roles }}</p>
            </div>
            <Check class="ml-auto size-5 text-brand" aria-label="인증 완료" />
          </div>
          <dl class="space-y-4 text-sm">
            <div class="flex justify-between gap-4">
              <dt class="shrink-0 text-muted-foreground">이메일</dt>
              <dd class="break-all text-right font-medium">{{ info.email }}</dd>
            </div>
            <div class="flex justify-between gap-4">
              <dt class="text-muted-foreground">로그인 방식</dt>
              <dd class="font-medium" data-testid="account-type">{{ accountLabel }}</dd>
            </div>
            <div class="flex justify-between gap-4">
              <dt class="text-muted-foreground">현재 상태</dt>
              <dd class="flex items-center gap-1.5 font-medium text-brand">
                <span class="size-1.5 rounded-full bg-brand" />로그인 유지 중
              </dd>
            </div>
            <div class="flex justify-between gap-4">
              <dt class="text-muted-foreground">인증 갱신 기한</dt>
              <dd class="font-medium">{{ expiresAt }}</dd>
            </div>
          </dl>
          <p class="mt-5 text-xs leading-relaxed text-muted-foreground">
            사용 중에는 인증이 자동으로 갱신됩니다. 최초 로그인 후 최대 8시간까지 유지됩니다.
          </p>
          <Button variant="outline" class="mt-7 h-11 w-full" :disabled="loggingOut" @click="logout">
            <LoaderCircle v-if="loggingOut" class="size-4 animate-spin" aria-hidden="true" /><LogOut
              v-else
              class="size-4"
              aria-hidden="true"
            />로그아웃
          </Button>
          <p class="mt-3 text-center text-xs text-muted-foreground">
            Microsoft 계정의 로그인 상태는 유지됩니다.
          </p>
          <nav class="mt-6" aria-label="이동할 화면">
            <h2 v-if="showOps" class="mb-3 text-sm font-semibold">이동할 화면</h2>
            <div class="grid gap-3">
              <DestinationCard
                to="/apps"
                :icon="LayoutDashboard"
                title="배포 포털"
                description="앱 개발·배포 요청과 승인"
                data-testid="go-portal"
              />
              <DestinationCard
                v-if="showOps"
                :href="opsUrl"
                :icon="ServerCog"
                title="운영 관리"
                description="운영 중인 앱의 상태·알림 관리"
                data-testid="go-ops"
              />
            </div>
          </nav>
        </template>
        <template v-else>
          <div class="grid gap-3">
            <Button
              v-for="(provider, index) in loginOptions"
              :key="provider ?? 'default'"
              :variant="index === 0 ? 'default' : 'outline'"
              class="h-14 w-full text-base font-semibold"
              :data-testid="`login-${provider ?? 'default'}`"
              @click="session.login(provider, appState)"
            >
              <Grid2X2 class="size-5" aria-hidden="true" />{{
                provider ? loginLabels[provider] : '회사 계정으로 로그인'
              }}<ArrowRight class="ml-auto size-4" aria-hidden="true" />
            </Button>
          </div>
          <p class="mt-5 flex items-center justify-center gap-1.5 text-xs text-muted-foreground">
            <ShieldCheck class="size-3.5" aria-hidden="true" />Microsoft 통합 인증으로 안전하게
            로그인합니다.
          </p>
        </template>
        <p
          v-if="error"
          role="alert"
          class="mt-5 rounded-lg border border-destructive/20 bg-destructive/5 p-3 text-sm leading-relaxed text-destructive"
        >
          {{ error }}
        </p>
        <p v-if="notice" role="status" class="mt-5 text-center text-sm text-muted-foreground">
          {{ notice }}
        </p>
      </div>
    </section>
  </main>
</template>
