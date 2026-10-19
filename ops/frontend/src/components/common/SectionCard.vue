<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '@/lib/utils'
import { Card } from '@/components/ui/card'

// 디자인의 카드: 헤어라인 테두리, 그림자 없음, 제목 줄 아래 구분선
const props = defineProps<{
  title?: string
  class?: HTMLAttributes['class']
  bodyClass?: HTMLAttributes['class']
}>()
</script>

<template>
  <Card :class="cn('gap-0 rounded-[10px] py-0 shadow-none ring-border', props.class)">
    <header
      v-if="title || $slots.actions"
      class="flex flex-wrap items-center justify-between gap-2 border-b px-6 py-4"
    >
      <h3 class="text-[17px] leading-[26px] font-bold">{{ title }}</h3>
      <slot name="actions" />
    </header>
    <div :class="cn('flex flex-col gap-4 p-6', props.bodyClass)">
      <slot />
    </div>
  </Card>
</template>
