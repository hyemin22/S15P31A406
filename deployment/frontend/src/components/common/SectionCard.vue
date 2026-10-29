<script setup lang="ts">
import type { HTMLAttributes } from 'vue'

// 페이지 본문의 흰 카드(x-page-contents). 제목은 x-box 제목과 같은 18px/700, 오른쪽 끝에 버튼 자리를 둡니다.
const props = defineProps<{
  title?: string
  class?: HTMLAttributes['class']
  bodyClass?: HTMLAttributes['class']
}>()
</script>

<template>
  <x-page-contents gap="large" class="section-card" :class="props.class">
    <header v-if="title || $slots.actions" class="section-card__header">
      <h3 class="section-card__title">{{ title }}</h3>
      <div v-if="$slots.actions" class="section-card__actions">
        <slot name="actions" />
      </div>
    </header>
    <div class="section-card__body" :class="props.bodyClass">
      <slot />
    </div>
  </x-page-contents>
</template>

<style scoped>
.section-card__header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm-md);
}
.section-card__title {
  margin: 0;
  color: var(--x-color-fg-base);
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
}
.section-card__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
  margin-left: auto;
}
.section-card__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
  min-width: 0;
}
</style>
