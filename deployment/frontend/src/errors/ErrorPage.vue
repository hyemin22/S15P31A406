<script setup lang="ts">
import { computed } from 'vue'
import { errorPages, errorStatus, gatewayNotFoundPage } from './error-pages'
import './error-page.css'

// gateway: Gateway에 맞는 경로가 없는 앱 주소의 404 화면. 플랫폼 소개와 뒤로 가기 버튼을 함께 보여 줍니다.
// 뒤로 가기는 생성기가 넣는 스크립트가 처리하고, 스크립트가 없거나 이전 페이지가 없으면 링크대로 플랫폼 홈으로 갑니다.
const props = withDefaults(
  defineProps<{ status?: number; homeUrl?: string; gateway?: boolean }>(),
  {
    status: 403,
    homeUrl: '/',
    gateway: false,
  },
)
const code = computed(() => (props.gateway ? 404 : errorStatus(props.status)))
const page = computed(() => (props.gateway ? gatewayNotFoundPage : errorPages[code.value]))
const intro = computed(() => ('intro' in page.value ? page.value.intro : undefined))
// 그림 아이콘(x-icon 이름)
const illustration = computed(
  () =>
    ({
      lock: 'lock-01',
      search: 'search-lg',
      clock: 'clock',
      request: 'help-circle',
      service: 'link-broken-01',
    })[page.value.icon],
)
</script>

<template>
  <div class="error-screen">
    <header class="error-header">
      <a :href="homeUrl" class="error-logo" aria-label="GSCode 플랫폼 홈">
        <span class="error-logo-mark"><x-icon icon="code-square-01" size="md" /></span>
        <span>GSCode<span class="error-logo-dot">.</span></span>
      </a>
      <span class="error-header-caption">아이디어가 서비스가 되는 곳</span>
    </header>

    <main id="main-content" class="error-main" aria-labelledby="error-title">
      <section class="error-content">
        <div class="error-eyebrow"><span aria-hidden="true" />{{ page.label }}</div>
        <h1 id="error-title">{{ page.title }}</h1>
        <p v-if="intro" class="error-intro">{{ intro }}</p>
        <p class="error-description">{{ page.description }}</p>
        <p class="error-hint">{{ page.hint }}</p>
        <div class="error-actions">
          <x-button
            v-if="gateway"
            :href="homeUrl"
            icon="arrow-left"
            text="이전 페이지로"
            class="error-button error-back-button"
            data-gscode-back
          />
          <x-button
            :href="homeUrl"
            shape="solid"
            color="primary"
            icon="home-01"
            trailing-icon="arrow-right"
            text="플랫폼 홈으로"
            class="error-button error-home-button"
          />
        </div>
        <p class="error-security-note">
          <x-icon icon="shield-tick" size="xs" />안전한 연결, 안심할 수 있는 업무 공간
        </p>
      </section>

      <div class="error-scene" aria-hidden="true">
        <div class="error-orbit error-orbit-outer" />
        <div class="error-orbit error-orbit-inner" />
        <span class="error-spark error-spark-one" />
        <span class="error-spark error-spark-two" />
        <span class="error-spark error-spark-three" />
        <span class="error-small-code">ERROR / {{ code }}</span>
        <div class="error-numeral">{{ code }}</div>
        <div class="error-icon-card">
          <span class="error-icon-halo"><x-icon :icon="illustration" size="2xl" /></span>
          <span class="error-icon-card-line" />
          <span class="error-icon-card-caption">GSCode Access</span>
        </div>
      </div>
    </main>
  </div>
</template>
