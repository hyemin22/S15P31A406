<script setup lang="ts">
import type { HTMLAttributes } from 'vue'

// SectionCard 모양의 스켈레톤: 제목 줄과 본문 몇 줄
const props = withDefaults(
  defineProps<{
    lines?: number
    /** 제목 줄을 둘지 */
    header?: boolean
    class?: HTMLAttributes['class']
  }>(),
  {
    lines: 3,
    header: true,
  },
)

const WIDTHS = ['100%', '83%', '67%', '75%']
</script>

<template>
  <x-page-contents gap="large" :class="props.class">
    <x-skeleton v-if="header" width="112px" height="24px" />
    <div class="skeleton-card__body">
      <x-skeleton
        v-for="line in lines"
        :key="line"
        :width="WIDTHS[(line - 1) % WIDTHS.length]"
      />
      <slot />
    </div>
  </x-page-contents>
</template>

<style scoped>
.skeleton-card__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-width: 0;
}
</style>
