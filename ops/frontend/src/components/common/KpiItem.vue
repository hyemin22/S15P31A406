<script setup lang="ts">
import { computed } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import { RouterLink } from 'vue-router'

// 요약 카드 하나(x-card 모양). to가 있으면 링크, selectable이면 필터 버튼, 둘 다 없으면 값만 보여 준다.
// detail은 값 아래에 붙이는 보조 숫자다(예: 심사 중 3). valueClass에는 x-fc-- 글자색 클래스를 준다.
const props = defineProps<{
  label: string
  value: string
  unit?: string
  detail?: string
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
    class="x-card kpi-item"
    :class="{ 'x-card--clickable': selectable || to, 'kpi-item--active': active }"
    @click="selectable && emit('select')"
  >
    <span class="kpi-item__label">{{ label }}</span>
    <b class="kpi-item__value" :class="valueClass">
      {{ value }}<small v-if="unit" class="kpi-item__unit">{{ unit }}</small>
    </b>
    <span v-if="detail" class="kpi-item__detail">{{ detail }}</span>
  </component>
</template>

<style scoped>
.kpi-item {
  gap: var(--x-spacing-2xs);
  font: inherit;
  color: var(--x-color-fg-base);
  text-align: left;
}
.kpi-item--active {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-selected);
}
.kpi-item__label,
.kpi-item__detail {
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
.kpi-item__value {
  font-size: 24px;
  font-weight: 700;
  line-height: 32px;
  font-variant-numeric: tabular-nums;
}
.kpi-item__unit {
  margin-left: var(--x-spacing-2xs);
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 400;
}
</style>
