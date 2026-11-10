<script setup lang="ts">
import { computed } from 'vue'
import type { GuideShot } from '@/lib/guide/guides'
import { guideImageUrl } from '@/lib/guide/images'

// 가이드의 화면 캡처와 주황 표시. 표시 번호는 아래 단계 목록(GuideSteps)의 번호와 같습니다.
// 표시는 꾸밈이라 화면 읽기 프로그램에는 숨기고, 뜻은 단계 목록 글자로 전합니다.
const props = defineProps<{ shot: GuideShot }>()
const src = computed(() => guideImageUrl(props.shot.image))
</script>

<template>
  <figure class="guide-shot">
    <img
      v-if="src"
      :src="src"
      :alt="shot.alt"
      :width="shot.width"
      :height="shot.height"
      loading="lazy"
      class="guide-shot__image"
    />
    <span
      v-for="mark in shot.marks"
      :key="`${mark.n}-${mark.x}-${mark.y}`"
      class="guide-shot__mark"
      :class="`guide-shot__mark--${mark.pos}`"
      :style="{ left: `${mark.x}%`, top: `${mark.y}%`, width: `${mark.w}%`, height: `${mark.h}%` }"
      :data-n="mark.n"
      aria-hidden="true"
    />
  </figure>
</template>

<style scoped>
.guide-shot {
  position: relative;
  margin: 0;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-md);
}
.guide-shot__image {
  display: block;
  width: 100%;
  height: auto;
  border-radius: var(--x-radius-md);
}
.guide-shot__mark {
  position: absolute;
  border: var(--x-border-width-lg) solid var(--x-color-fg-highlight);
  border-radius: var(--x-radius-xs);
  pointer-events: none;
}
.guide-shot__mark::after {
  position: absolute;
  width: 20px;
  height: 20px;
  border-radius: var(--x-radius-xs);
  background: var(--x-color-fg-highlight);
  color: var(--x-color-fg-primary-invert);
  font-size: 12px;
  font-weight: 700;
  line-height: 20px;
  text-align: center;
  content: attr(data-n);
}
.guide-shot__mark--in::after {
  top: 2px;
  left: 2px;
}
.guide-shot__mark--left::after {
  top: 50%;
  right: calc(100% + 4px);
  transform: translateY(-50%);
}
.guide-shot__mark--right::after {
  top: 50%;
  left: calc(100% + 4px);
  transform: translateY(-50%);
}
.guide-shot__mark--below::after {
  top: calc(100% + 4px);
  left: 50%;
  transform: translateX(-50%);
}
</style>
