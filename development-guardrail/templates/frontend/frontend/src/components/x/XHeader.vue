<script setup lang="ts">
import { computed } from 'vue'
import XTooltipButton from './XTooltipButton.vue'

const props = withDefaults(
  defineProps<{
    text?: string
    subtext?: string
    info?: string
    size?: 'h1' | 'h2' | 'h3' | 'h4' | 'h5' | 'h6'
    /** 이 저장소 추가: 글자 크기와 다른 제목 단계가 필요할 때 (페이지 제목은 보통 size="h3" as="h1") */
    as?: 'h1' | 'h2' | 'h3' | 'h4' | 'h5' | 'h6' | 'div'
  }>(),
  { text: undefined, subtext: undefined, info: undefined, size: 'h4', as: undefined },
)

const tag = computed(() => props.as ?? props.size)
</script>

<template>
  <header class="x-header" :class="`x-header--${size}`">
    <div class="x-header__main">
      <component :is="tag" class="x-header__title">
        <slot>{{ text }}</slot>
      </component>
      <XTooltipButton v-if="info" :text="info" size="xsmall" />
      <slot name="icons" />
      <div v-if="$slots.breadcrumb || $slots.action" class="x-header__end">
        <slot name="action" />
        <nav v-if="$slots.breadcrumb" class="x-header__breadcrumb" aria-label="현재 위치">
          <slot name="breadcrumb" />
        </nav>
      </div>
    </div>
    <p v-if="subtext || $slots.subtext" class="x-header__subtext">
      <slot name="subtext">{{ subtext }}</slot>
    </p>
  </header>
</template>

<style>
.x-header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.x-header__main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.x-header__title {
  margin: 0;
  color: var(--x-color-fg-base);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.x-header--h1 .x-header__title {
  font-size: 28px;
  line-height: 36px;
}
.x-header--h2 .x-header__title {
  font-size: 24px;
  line-height: 32px;
}
.x-header--h3 .x-header__title {
  font-size: 20px;
  line-height: 24px;
}
.x-header--h4 .x-header__title {
  font-size: 16px;
  line-height: 24px;
}
.x-header--h5 .x-header__title {
  font-size: 14px;
  line-height: 20px;
}
.x-header--h6 .x-header__title {
  font-size: 13px;
  line-height: 20px;
}
.x-header__end {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  margin-left: auto;
}
.x-header__breadcrumb {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-neutral);
  font-size: 13px;
  font-weight: 500;
  line-height: 18px;
}
.x-header__subtext {
  color: var(--x-color-fg-tertiary);
}
</style>
