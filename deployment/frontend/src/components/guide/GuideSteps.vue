<script setup lang="ts">
import type { GuideStep } from '@/lib/guide/guides'

// 가이드 단계 목록. 번호가 있는 단계는 캡처 위 같은 번호의 표시를 가리키고,
// 번호가 없는 단계(다른 화면에서 하는 일 · AI가 하는 일)는 점으로 보입니다.
defineProps<{ steps: GuideStep[] }>()
</script>

<template>
  <ol class="guide-steps">
    <li v-for="(step, index) in steps" :key="index" class="guide-steps__item">
      <span v-if="step.n" class="guide-steps__no">{{ step.n }}</span>
      <span v-else class="guide-steps__dot" aria-hidden="true">•</span>
      <span class="guide-steps__text">{{ step.text }}</span>
    </li>
  </ol>
</template>

<style scoped>
.guide-steps {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-steps__item {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  font-size: 14px;
  line-height: 22px;
}
.guide-steps__no,
.guide-steps__dot {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  margin-top: 1px;
  border-radius: var(--x-radius-xs);
  font-size: 12px;
  font-weight: 700;
}
.guide-steps__no {
  background: var(--x-color-fg-highlight);
  color: var(--x-color-fg-primary-invert);
}
.guide-steps__dot {
  color: var(--x-color-fg-hint);
  font-size: 16px;
}
.guide-steps__text {
  min-width: 0;
}
</style>
