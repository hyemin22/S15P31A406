<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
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
import { getSession } from '@/auth/runtime'

const session = getSession()
const router = useRouter()
const { info, busy, error, notice } = session
const roleLabels: Record<string, string> = {
  DEVELOPER: '현업 개발자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}
const isAdmin = computed(() => info.value?.roles.includes('ADMIN') === true)
// 운영 관리 화면은 다른 앱이라 같은 탭에서 주소로 옮겨 갑니다. 비우면 운영 관리 선택지를 숨깁니다.
const opsUrl = import.meta.env.VITE_OPS_URL || ''
const destinationClass =
  'group flex items-center gap-3 rounded-lg border bg-card p-4 text-left outline-none transition-colors hover:border-brand hover:bg-brand-soft focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50'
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
          회사 계정으로 안전하게 연결되었습니다.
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
              <dd class="font-medium">Microsoft 회사 계정</dd>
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
          <Button variant="outline" class="mt-7 h-11 w-full" :disabled="busy" @click="logout">
            <LoaderCircle v-if="busy" class="size-4 animate-spin" aria-hidden="true" /><LogOut
              v-else
              class="size-4"
              aria-hidden="true"
            />로그아웃
          </Button>
          <p class="mt-3 text-center text-xs text-muted-foreground">
            Microsoft 계정의 로그인 상태는 유지됩니다.
          </p>
          <nav v-if="isAdmin" class="mt-6" aria-labelledby="destination-title">
            <h2 id="destination-title" class="mb-3 text-sm font-semibold">이동할 화면</h2>
            <div class="grid gap-3">
              <RouterLink to="/dashboard" :class="destinationClass" data-testid="go-portal">
                <LayoutDashboard class="size-5 shrink-0 text-brand" aria-hidden="true" />
                <span class="min-w-0 flex-1">
                  <span class="block font-semibold">배포 포털</span>
                  <span class="mt-0.5 block text-xs text-muted-foreground"
                    >앱 개발·배포 요청과 승인</span
                  >
                </span>
                <ArrowRight
                  class="size-4 shrink-0 text-muted-foreground group-hover:text-brand"
                  aria-hidden="true"
                />
              </RouterLink>
              <a v-if="opsUrl" :href="opsUrl" :class="destinationClass" data-testid="go-ops">
                <ServerCog class="size-5 shrink-0 text-brand" aria-hidden="true" />
                <span class="min-w-0 flex-1">
                  <span class="block font-semibold">운영 관리</span>
                  <span class="mt-0.5 block text-xs text-muted-foreground"
                    >운영 중인 앱의 상태·알림 관리</span
                  >
                </span>
                <ArrowRight
                  class="size-4 shrink-0 text-muted-foreground group-hover:text-brand"
                  aria-hidden="true"
                />
              </a>
            </div>
          </nav>
          <Button v-else as-child class="mt-4 w-full">
            <RouterLink to="/dashboard">대시보드로 가기</RouterLink>
          </Button>
          <Button v-if="isAdmin" as-child variant="outline" class="mt-3 w-full">
            <RouterLink to="/admin/users">사용자 · 역할 관리</RouterLink>
          </Button>
        </template>
        <template v-else>
          <Button class="h-14 w-full text-base font-semibold" @click="session.login">
            <Grid2X2 class="size-5" aria-hidden="true" />회사 계정으로 로그인<ArrowRight
              class="ml-auto size-4"
              aria-hidden="true"
            />
          </Button>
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
