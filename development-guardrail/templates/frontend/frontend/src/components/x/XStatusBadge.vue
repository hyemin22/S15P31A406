<script setup lang="ts">
import XBadge from './XBadge.vue'
import type { XBadgeColor } from './shared'

withDefaults(
  defineProps<{
    text?: string
    color?: XBadgeColor
    size?: 'small' | 'medium'
  }>(),
  { text: undefined, color: 'neutral', size: 'medium' },
)
</script>

<template>
  <XBadge shape="status" :text="text" :color="color" :size="size"><slot>{{ text }}</slot></XBadge>
</template>
