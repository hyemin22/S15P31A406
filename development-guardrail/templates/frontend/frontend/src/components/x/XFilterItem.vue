<script setup lang="ts">
import { computed, inject, onBeforeUnmount, onMounted, provide, ref } from 'vue'
import { X_FILTER_BOX_KEY, type XFilterEntry } from './XFilterBox.vue'
import { X_ITEM_KEY, useXId } from './shared'

const props = withDefaults(
  defineProps<{
    label?: string
    /** 라벨 앞 빨간 * (안쪽 입력이 rules="required"면 자동으로 켭니다) */
    required?: boolean
    /** 라벨 폭: tiny 80 · short 120(기본) · medium 160 · long 200 px, 또는 숫자(px)·CSS 길이 */
    labelWidth?: 'tiny' | 'short' | 'medium' | 'long' | number | string
    /** 라벨 없이 입력만 */
    noLabel?: boolean
    /** 차지할 칸 수 */
    span?: number
  }>(),
  { label: undefined, required: false, labelWidth: 'short', noLabel: false, span: 1 },
)

const LABEL_WIDTH: Record<string, string> = {
  tiny: '80px',
  short: '120px',
  medium: '160px',
  long: '200px',
}

const inputId = useXId('x-filter-item')
const innerRequired = ref(false)

provide(X_ITEM_KEY, {
  inputId,
  setRequired: (value: boolean) => {
    innerRequired.value = value
  },
})

// x-filter-box가 접혀 있을 때 첫 줄을 넘는 항목은 숨깁니다.
const box = inject(X_FILTER_BOX_KEY, null)
const root = ref<HTMLElement>()
const entry: XFilterEntry = { el: root, span: computed(() => props.span) }
onMounted(() => box?.register(entry))
onBeforeUnmount(() => box?.unregister(entry))
const hidden = computed(() => box?.isHidden(entry) ?? false)

const showRequired = computed(() => props.required || innerRequired.value)
const width = computed(() => {
  const value = props.labelWidth
  if (typeof value === 'number') return `${value}px`
  return LABEL_WIDTH[value] ?? value
})
const style = computed(() => ({
  gridColumn: props.span > 1 ? `span ${props.span}` : undefined,
  '--x-filter-label-width': width.value,
}))
</script>

<template>
  <div
    ref="root"
    class="x-filter-item"
    :class="{ 'x-filter-item--no-label': noLabel }"
    :style="style"
    :hidden="hidden || undefined"
  >
    <label v-if="!noLabel" :id="`${inputId}-label`" :for="inputId" class="x-filter-item__label">
      <span v-if="showRequired" class="x-filter-item__required" aria-hidden="true">*</span>
      <slot name="label">{{ label }}</slot>
      <span v-if="showRequired" class="sr-only">(필수)</span>
    </label>
    <div class="x-filter-item__content">
      <slot />
    </div>
  </div>
</template>

<style>
/* 조회 조건 한 칸: 라벨 13px/500 · 왼쪽 padding 30px · 높이 28px */
.x-filter-item {
  display: flex;
  align-items: flex-start;
  min-width: 0;
}
.x-filter-item[hidden] {
  display: none;
}
.x-filter-item__label {
  display: flex;
  flex: none;
  align-items: center;
  width: var(--x-filter-label-width, 120px);
  min-height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-xs) var(--x-spacing-sm) var(--x-spacing-xs) 30px;
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 500;
  line-height: 18px;
  overflow-wrap: anywhere;
}
.x-filter-item__required {
  margin-right: var(--x-spacing-2xs);
  color: var(--x-color-fg-error);
}
.x-filter-item__content {
  display: flex;
  flex: 1 1 0%;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.x-filter-item--no-label .x-filter-item__content {
  padding-left: 30px;
}
.x-filter-item__content > .x-field {
  flex: 1 1 0%;
}
</style>
