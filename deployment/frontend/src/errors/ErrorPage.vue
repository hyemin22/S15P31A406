<script setup lang="ts">
import { computed } from 'vue'
import {
  ArrowRight,
  CircleHelp,
  Clock3,
  House,
  LockKeyhole,
  Search,
  ShieldCheck,
  SquareCode,
  Unplug,
} from '@lucide/vue'
import { Button } from '@/components/ui/button'
import { errorPages, errorStatus } from './error-pages'
import './error-page.css'

const props = withDefaults(defineProps<{ status?: number; homeUrl?: string }>(), {
  status: 403,
  homeUrl: '/',
})
const code = computed(() => errorStatus(props.status))
const page = computed(() => errorPages[code.value])
const illustration = computed(
  () =>
    ({
      lock: LockKeyhole,
      search: Search,
      clock: Clock3,
      request: CircleHelp,
      service: Unplug,
    })[page.value.icon],
)
</script>

<template>
  <div class="error-screen">
    <header class="error-header">
      <a :href="homeUrl" class="error-logo" aria-label="GSCode 플랫폼 홈">
        <span class="error-logo-mark"
          ><SquareCode :size="23" :stroke-width="1.8" aria-hidden="true"
        /></span>
        <span>GSCode<span class="error-logo-dot">.</span></span>
      </a>
      <span class="error-header-caption">아이디어가 서비스가 되는 곳</span>
    </header>

    <main id="main-content" class="error-main" aria-labelledby="error-title">
      <section class="error-content">
        <div class="error-eyebrow"><span aria-hidden="true" />{{ page.label }}</div>
        <h1 id="error-title">{{ page.title }}</h1>
        <p class="error-description">{{ page.description }}</p>
        <p class="error-hint">{{ page.hint }}</p>
        <div class="error-actions">
          <Button as-child size="lg" class="error-home-button">
            <a :href="homeUrl"
              ><House aria-hidden="true" />플랫폼 홈으로<ArrowRight aria-hidden="true"
            /></a>
          </Button>
        </div>
        <p class="error-security-note">
          <ShieldCheck :size="15" aria-hidden="true" />안전한 연결, 안심할 수 있는 업무 공간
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
          <span class="error-icon-halo"
            ><component :is="illustration" :size="48" :stroke-width="1.55"
          /></span>
          <span class="error-icon-card-line" />
          <span class="error-icon-card-caption">GSCode Access</span>
        </div>
      </div>
    </main>
  </div>
</template>
