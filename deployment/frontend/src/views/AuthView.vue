<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import DestinationCard from '@/components/common/DestinationCard.vue'
import GscLogo from '@/components/layout/GscLogo.vue'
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
  <main class="auth">
    <section class="auth__card" aria-labelledby="page-title" :aria-busy="busy">
      <header class="auth__header">
        <div class="auth__brand">
          <GscLogo class="auth__logo" />
          <span class="auth__name">GSCode</span>
          <span class="auth__divider" aria-hidden="true" />
          <span class="auth__service">GS칼텍스 개발 플랫폼</span>
        </div>
        <!-- 페이지 제목(x-header h3와 같은 20px/600). 머리말(header) 안이라 x-header 대신 h1을 둡니다. -->
        <h1 id="page-title" class="auth__title">
          {{ info ? '로그인되었습니다' : '개발 · 배포 · 운영 플랫폼' }}
        </h1>
        <p v-if="info" class="auth__muted">{{ accountLabel }}으로 안전하게 연결되었습니다.</p>
      </header>
      <div class="auth__body">
        <div v-if="busy && !info" role="status" class="auth__status">
          <x-icon icon="loading-01" />로그인 상태를 확인하고 있습니다
        </div>
        <template v-else-if="info">
          <div class="auth__member">
            <span class="auth__avatar"><x-icon icon="user-01" size="sm-md" /></span>
            <div>
              <p class="auth__member-name">{{ info.name }}</p>
              <p class="auth__member-role">{{ roles }}</p>
            </div>
            <x-icon icon="check" size="sm-md" label="인증 완료" class="auth__check" />
          </div>
          <dl class="auth__facts">
            <div>
              <dt>이메일</dt>
              <dd class="hp-break">{{ info.email }}</dd>
            </div>
            <div>
              <dt>로그인 방식</dt>
              <dd data-testid="account-type">{{ accountLabel }}</dd>
            </div>
            <div>
              <dt>현재 상태</dt>
              <dd class="auth__state"><span class="auth__dot" />로그인 유지 중</dd>
            </div>
            <div>
              <dt>인증 갱신 기한</dt>
              <dd>{{ expiresAt }}</dd>
            </div>
          </dl>
          <p class="auth__note">
            사용 중에는 인증이 자동으로 갱신됩니다. 최초 로그인 후 최대 8시간까지 유지됩니다.
          </p>
          <x-button
            :icon="loggingOut ? 'loading-01' : 'log-out-01'"
            text="로그아웃"
            class="auth__wide"
            :disabled="loggingOut"
            @click="logout"
          />
          <p class="auth__note auth__note--center">Microsoft 계정의 로그인 상태는 유지됩니다.</p>
          <nav class="auth__destinations" aria-label="이동할 화면">
            <h2 v-if="showOps" class="auth__destinations-title">이동할 화면</h2>
            <DestinationCard
              to="/apps"
              icon="layout-alt-01"
              title="배포 포털"
              description="앱 개발·배포 요청과 승인"
              data-testid="go-portal"
            />
            <DestinationCard
              v-if="showOps"
              :href="opsUrl"
              icon="server-01"
              title="운영 관리"
              description="운영 중인 앱의 상태·알림 관리"
              data-testid="go-ops"
            />
          </nav>
        </template>
        <template v-else>
          <div class="auth__logins">
            <x-button
              v-for="(provider, index) in loginOptions"
              :key="provider ?? 'default'"
              :shape="index === 0 ? 'solid' : 'border'"
              :color="index === 0 ? 'primary' : 'neutral'"
              icon="grid-01"
              trailing-icon="arrow-right"
              class="auth__wide auth__login"
              :data-testid="`login-${provider ?? 'default'}`"
              :text="provider ? loginLabels[provider] : '회사 계정으로 로그인'"
              @click="session.login(provider, appState)"
            />
          </div>
          <p class="auth__note auth__note--center auth__secure">
            <x-icon icon="shield-tick" size="xs" />Microsoft 통합 인증으로 안전하게 로그인합니다.
          </p>
        </template>
        <p v-if="error" role="alert" class="auth__error">
          {{ error }}
        </p>
        <p v-if="notice" role="status" class="auth__muted auth__note--center">
          {{ notice }}
        </p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.auth {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100svh;
  padding: var(--x-spacing-5xl) var(--x-spacing-lg-xl);
  background: var(--x-color-bg-page);
}
.auth__card {
  width: 100%;
  max-width: 440px;
  overflow: hidden;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.auth__header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-3xl) var(--x-spacing-3xl) var(--x-spacing-xl);
  border-bottom: var(--x-border-width-lg) solid var(--x-color-border-primary);
}
.auth__brand {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  margin-bottom: var(--x-spacing-md);
}
.auth__logo {
  width: var(--x-size-base-md);
  height: var(--x-size-base-md);
}
.auth__name {
  color: var(--x-color-fg-primary);
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
}
.auth__divider {
  width: var(--x-border-width-md);
  height: var(--x-size-base-xs-sm);
  background: var(--x-color-border-divider);
}
.auth__service {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
}
.auth__title {
  font-size: 20px;
  font-weight: 600;
  line-height: 28px;
}
.auth__muted {
  color: var(--x-color-fg-secondary);
}
.auth__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg-xl);
  padding: var(--x-spacing-3xl);
}
.auth__status {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg) 0;
  color: var(--x-color-fg-secondary);
}
.auth__member {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-primary-tint);
}
.auth__avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-lg);
  height: var(--x-size-base-lg);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-primary);
}
.auth__member-name {
  font-weight: 600;
}
.auth__member-role {
  color: var(--x-color-fg-primary-bold);
}
.auth__check {
  margin-left: auto;
  color: var(--x-color-fg-primary);
}
.auth__facts {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.auth__facts > div {
  display: flex;
  justify-content: space-between;
  gap: var(--x-spacing-lg);
}
.auth__facts dt {
  flex: none;
  color: var(--x-color-fg-secondary);
}
.auth__facts dd {
  font-weight: 500;
  text-align: right;
}
.auth__state {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-primary-bold);
}
.auth__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-primary);
}
.auth__note {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.auth__note--center {
  text-align: center;
}
.auth__secure {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-xs);
}
.auth__wide {
  width: 100%;
}
.auth__logins {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
/* 로그인은 이 화면의 유일한 행동이라 버튼을 넓고 크게 둡니다. */
.auth__login {
  justify-content: flex-start;
  height: var(--x-size-base-lg);
}
.auth__login :deep(.x-button__text) {
  flex: 1 1 auto;
}
.auth__destinations {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.auth__destinations-title {
  font-size: 13px;
  font-weight: 600;
}
.auth__error {
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
</style>
