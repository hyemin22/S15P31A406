<script setup lang="ts">
import { gapValue, type XGap } from './shared'

withDefaults(
  defineProps<{
    /** 카드 안 간격. 기본 xlarge(24px) */
    gap?: XGap
  }>(),
  { gap: 'xlarge' },
)
</script>

<template>
  <section class="x-page-contents" :style="{ gap: gapValue(gap) }">
    <slot />
  </section>
</template>

<style>
/* 페이지 본문의 흰 콘텐츠 카드 (실측: radius 8px, padding 16px 20px 20px) */
.x-page-contents {
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl) var(--x-spacing-lg-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
</style>
