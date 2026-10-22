<script setup lang="ts">
import { CheckIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'

// 새 앱 만들기(PRJ-02)와 저장소 생성(PRJ-02b)의 진행 단계
const STEPS = ['기본 정보', '저장소 생성', 'Codex로 시작']

defineProps<{
  /** 지금 단계(0부터) */
  current: number
}>()
</script>

<template>
  <ol class="flex flex-wrap items-center gap-2" aria-label="진행 단계">
    <li
      v-for="(step, index) in STEPS"
      :key="step"
      :aria-current="index === current ? 'step' : undefined"
      class="flex items-center gap-2"
    >
      <span
        :class="
          cn(
            'grid size-6 place-items-center rounded-full border text-caption',
            index < current && 'border-success bg-success-soft text-success-soft-foreground',
            index === current && 'border-primary bg-primary text-primary-foreground',
            index > current && 'text-muted-foreground',
          )
        "
        aria-hidden="true"
      >
        <CheckIcon v-if="index < current" class="size-3.5" />
        <template v-else>{{ index + 1 }}</template>
      </span>
      <span :class="cn(index === current ? 'font-bold' : 'text-muted-foreground')">{{ step }}</span>
      <span v-if="index < STEPS.length - 1" class="mx-1 h-px w-6 bg-border" aria-hidden="true" />
    </li>
  </ol>
</template>
