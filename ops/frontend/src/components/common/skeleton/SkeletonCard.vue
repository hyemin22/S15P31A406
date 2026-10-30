<script setup lang="ts">
// SectionCard 모양의 스켈레톤: 제목 줄과 본문 몇 줄
withDefaults(
  defineProps<{
    lines?: number
    /** 제목 줄을 둘지 */
    header?: boolean
  }>(),
  {
    lines: 3,
    header: true,
  },
)

const WIDTHS = ['100%', '83%', '67%', '75%']
</script>

<template>
  <x-page-contents gap="large">
    <x-skeleton v-if="header" width="112px" height="24px" />
    <x-box contents-gap="medium">
      <x-skeleton
        v-for="line in lines"
        :key="line"
        :width="WIDTHS[(line - 1) % WIDTHS.length]"
        height="16px"
      />
      <slot />
    </x-box>
  </x-page-contents>
</template>
