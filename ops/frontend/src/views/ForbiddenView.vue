<script setup lang="ts">
import { getSession } from '@/auth/session'

// 관리자가 아닌 회원에게 운영 관리 레이아웃·메뉴·데이터 없이 이 안내만 보여 줍니다(S15P31A406-262).
const portalHome = getSession().portalHome()
</script>

<template>
  <main class="forbidden">
    <x-page-contents gap="large" class="forbidden__card">
      <x-icon icon="shield-zap" size="xl" class="forbidden__icon" />
      <x-box contents-gap="xsmall">
        <h1 class="forbidden__title">권한이 없습니다</h1>
        <p class="x-fc--secondary">운영 관리는 관리자만 쓸 수 있습니다.</p>
      </x-box>
      <x-button shape="solid" color="primary" :href="portalHome" text="배포 포털로 가기" />
    </x-page-contents>
  </main>
</template>

<style scoped>
.forbidden {
  display: grid;
  place-items: center;
  min-height: 100vh;
  padding: var(--x-spacing-xl);
  background: var(--x-color-bg-page);
}
.forbidden__card {
  align-items: center;
  max-width: 384px;
  text-align: center;
}
.forbidden__icon {
  color: var(--x-color-fg-neutral);
}
.forbidden__title {
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
}
</style>
