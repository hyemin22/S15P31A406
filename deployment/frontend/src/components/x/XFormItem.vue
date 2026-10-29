<script setup lang="ts">
import { computed, provide, ref } from 'vue'
import XTooltipButton from './XTooltipButton.vue'
import { X_ITEM_KEY, useXId } from './shared'

const props = withDefaults(
  defineProps<{
    label?: string
    /** 라벨 앞 빨간 * (안쪽 입력이 rules="required"면 자동으로 켭니다) */
    required?: boolean
    /** 라벨 옆 도움말 툴팁 */
    info?: string
    /** 차지할 열 수 */
    span?: number
    /** 긴 라벨을 이 줄 수에서 말줄임 */
    lines?: number
    /** 빈 칸 */
    empty?: boolean
  }>(),
  { label: undefined, required: false, info: undefined, span: 1, lines: undefined, empty: false },
)

const inputId = useXId('x-form-item')
const innerRequired = ref(false)

provide(X_ITEM_KEY, {
  inputId,
  setRequired: (value: boolean) => {
    innerRequired.value = value
  },
})

const showRequired = computed(() => props.required || innerRequired.value)
const style = computed(() => ({
  gridColumn: props.span > 1 ? `span ${props.span}` : undefined,
}))
const labelStyle = computed(() =>
  props.lines
    ? { '-webkit-line-clamp': String(props.lines), lineClamp: String(props.lines) }
    : undefined,
)
</script>

<template>
  <div class="x-form-item" :class="{ 'x-form-item--empty': empty }" :style="style">
    <div class="x-form-item__label">
      <template v-if="!empty">
        <label
          :id="`${inputId}-label`"
          :for="inputId"
          class="x-form-item__label-text"
          :class="{ 'x-form-item__label-text--clamp': lines }"
          :style="labelStyle"
          :title="lines ? label : undefined"
        >
          <span v-if="showRequired" class="x-form-item__required" aria-hidden="true">*</span>
          <slot name="label">{{ label }}</slot>
          <span v-if="showRequired" class="sr-only">(필수)</span>
        </label>
        <XTooltipButton v-if="info" :text="info" size="xsmall" />
      </template>
    </div>
    <div class="x-form-item__content">
      <slot v-if="!empty" />
    </div>
  </div>
</template>

<style>
/* 폼 항목: 라벨 36px · 14px/500 · 왼쪽 padding 15px, 항목 사이 1px 선 */
.x-form-item {
  display: grid;
  grid-template-columns: var(--x-form-label-width, 120px) minmax(0, 1fr);
  min-width: 0;
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
}
.x-form-item__label {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
  min-height: 36px;
  padding: 6px var(--x-spacing-sm) 6px 15px;
  background: var(--x-color-bg-secondary);
  color: var(--x-color-fg-secondary);
  font-size: 14px;
  font-weight: 500;
  line-height: 20px;
}
.x-form-item__label-text {
  min-width: 0;
  overflow-wrap: anywhere;
}
.x-form-item__label-text--clamp {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.x-form-item__required {
  margin-right: var(--x-spacing-2xs);
  color: var(--x-color-fg-error);
}
.x-form-item__content {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  padding: var(--x-spacing-xs) var(--x-spacing-sm);
}
.x-form-item__content > .x-field {
  flex: 1 1 0%;
}
</style>
