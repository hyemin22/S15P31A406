<script setup lang="ts">
import { computed } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import { RouterLink } from 'vue-router'
import { cn } from '@/lib/utils'

// 요약 띠의 칸 하나. to가 있으면 링크, selectable이면 필터 버튼, 둘 다 없으면 값만 보여 준다.
const props = defineProps<{
  label: string
  value: string
  unit?: string
  to?: RouteLocationRaw
  selectable?: boolean
  active?: boolean
  valueClass?: string
}>()

const emit = defineEmits<{
  select: []
}>()

const tag = computed(() => {
  if (props.to) {
    return RouterLink
  }
  return props.selectable ? 'button' : 'div'
})
</script>

<template>
  <component
    :is="tag"
    :to="to"
    :type="selectable ? 'button' : undefined"
    :aria-pressed="selectable ? active : undefined"
    :class="
      cn(
        'relative flex min-w-[150px] flex-1 flex-col gap-0.5 border-l px-6 py-4 text-left text-foreground first:border-l-0',
        (selectable || to) && 'cursor-pointer hover:bg-background',
        to && 'bg-background',
        active &&
          'after:absolute after:inset-x-6 after:bottom-0 after:h-[3px] after:rounded-t-[3px] after:bg-brand',
      )
    "
    @click="selectable && emit('select')"
  >
    <span class="text-[13px] leading-5 text-muted-foreground">{{ label }}</span>
    <b :class="cn('text-[26px] leading-9 font-bold tracking-[-0.3px] tabular-nums', valueClass)">
      {{ value
      }}<small v-if="unit" class="ml-0.5 text-sm font-normal text-muted-foreground">{{
        unit
      }}</small>
    </b>
  </component>
</template>
