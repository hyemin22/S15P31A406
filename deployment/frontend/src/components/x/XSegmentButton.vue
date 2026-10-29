<script setup lang="ts">
import { computed } from 'vue'
import { itemText as readText, itemValue as readValue } from './shared'

type SegmentItem = Record<string, unknown> & { disabled?: boolean }

const props = withDefaults(
  defineProps<{
    items: SegmentItem[]
    /** border: 붙은 테두리 버튼, solid: 회색 트랙 안 흰 알약, borderless: 선택만 연한 배경 */
    shape?: 'border' | 'solid' | 'borderless'
    disabled?: boolean
    itemText?: string
    itemValue?: string
    /** 이 저장소 추가: 묶음 이름(화면 읽기 프로그램용) */
    label?: string
  }>(),
  { shape: 'border', disabled: false, itemText: 'text', itemValue: 'value', label: undefined },
)

const model = defineModel<unknown>()
const emit = defineEmits<{ change: [value: unknown] }>()

const buttons: HTMLButtonElement[] = []

function setButton(el: unknown, index: number) {
  if (el instanceof HTMLButtonElement) buttons[index] = el
}

const options = computed(() =>
  props.items.map((item) => ({
    text: readText(item, props.itemText),
    value: readValue(item, props.itemValue),
    disabled: props.disabled || item.disabled === true,
  })),
)

const checkedIndex = computed(() =>
  options.value.findIndex((option) => option.value === model.value),
)
/** 탭 키로 들어오는 항목: 선택 항목, 없으면 첫 사용 가능 항목 */
const focusIndex = computed(() =>
  checkedIndex.value >= 0 && !options.value[checkedIndex.value]?.disabled
    ? checkedIndex.value
    : options.value.findIndex((option) => !option.disabled),
)

function select(index: number) {
  const option = options.value[index]
  if (!option || option.disabled || option.value === model.value) return
  model.value = option.value
  emit('change', option.value)
}

function step(from: number, delta: number): number {
  const count = options.value.length
  for (let offset = 1; offset <= count; offset += 1) {
    const index = (from + delta * offset + count * offset) % count
    if (!options.value[index]?.disabled) return index
  }
  return from
}

function onKeydown(event: KeyboardEvent, index: number) {
  let next: number | null = null
  if (event.key === 'ArrowRight' || event.key === 'ArrowDown') next = step(index, 1)
  else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') next = step(index, -1)
  else if (event.key === 'Home') next = step(-1, 1)
  else if (event.key === 'End') next = step(options.value.length, -1)
  if (next == null) return
  event.preventDefault()
  select(next)
  buttons[next]?.focus()
}
</script>

<template>
  <div
    class="x-segment-button"
    :class="[`x-segment-button--${shape}`, { 'x-segment-button--disabled': disabled }]"
    role="radiogroup"
    :aria-label="label"
    :aria-disabled="disabled || undefined"
  >
    <button
      v-for="(option, index) in options"
      :key="index"
      :ref="(el) => setButton(el, index)"
      type="button"
      role="radio"
      class="x-segment-button__item"
      :class="{ 'x-segment-button__item--checked': index === checkedIndex }"
      :aria-checked="index === checkedIndex"
      :tabindex="index === focusIndex ? 0 : -1"
      :disabled="option.disabled"
      @click="select(index)"
      @keydown="onKeydown($event, index)"
    >
      {{ option.text }}
    </button>
  </div>
</template>

<style>
.x-segment-button {
  display: inline-flex;
  flex: none;
  align-items: center;
  max-width: 100%;
}
.x-segment-button__item {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: var(--x-size-base-sm-md);
  border: 0;
  background: transparent;
  color: var(--x-color-fg-base);
  font-size: 13px;
  font-weight: 500;
  line-height: 20px;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.15s,
    color 0.15s,
    border-color 0.15s;
}
.x-segment-button__item:focus-visible {
  z-index: 2;
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-segment-button__item:disabled {
  cursor: not-allowed;
}

/* border: 선택 primary 배경 흰 글자, 나머지 흰 배경 회색 테두리 */
.x-segment-button--border .x-segment-button__item {
  padding: 0 15px;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  background: var(--x-color-bg-base);
  font-weight: 600;
}
.x-segment-button--border .x-segment-button__item + .x-segment-button__item {
  margin-left: calc(-1 * var(--x-border-width-md));
}
.x-segment-button--border .x-segment-button__item:first-child {
  border-radius: var(--x-radius-sm) 0 0 var(--x-radius-sm);
}
.x-segment-button--border .x-segment-button__item:last-child {
  border-radius: 0 var(--x-radius-sm) var(--x-radius-sm) 0;
}
.x-segment-button--border .x-segment-button__item:only-child {
  border-radius: var(--x-radius-sm);
}
.x-segment-button--border
  .x-segment-button__item:hover:not(:disabled, .x-segment-button__item--checked) {
  background: var(--x-color-bg-hover);
}
.x-segment-button--border .x-segment-button__item--checked {
  z-index: 1;
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-primary-invert);
}
.x-segment-button--border .x-segment-button__item:disabled {
  background: var(--x-color-bg-disabled);
  color: var(--x-color-fg-disabled);
}
.x-segment-button--border .x-segment-button__item--checked:disabled {
  border-color: var(--x-color-border-base);
  background: var(--x-color-bg-fill);
}

/* solid: 회색 트랙 안 흰 알약 */
.x-segment-button--solid {
  gap: var(--x-spacing-2xs);
  padding: var(--x-spacing-2xs);
  border-radius: var(--x-radius-md);
  background: var(--x-color-bg-tertiary);
}
.x-segment-button--solid .x-segment-button__item {
  height: var(--x-size-base-sm);
  padding: var(--x-spacing-2xs) var(--x-spacing-md);
  border-radius: var(--x-radius-sm);
  color: var(--x-color-fg-tertiary);
}
.x-segment-button--solid .x-segment-button__item:hover:not(:disabled) {
  color: var(--x-color-fg-base);
}
.x-segment-button--solid .x-segment-button__item--checked {
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  font-weight: 600;
}
.x-segment-button--solid .x-segment-button__item:disabled {
  color: var(--x-color-fg-disabled);
}

/* borderless: 선택만 연한 primary 배경 */
.x-segment-button--borderless {
  gap: var(--x-spacing-2xs);
}
.x-segment-button--borderless .x-segment-button__item {
  padding: 0 var(--x-spacing-md);
  border-radius: var(--x-radius-md);
  color: var(--x-color-fg-neutral);
}
.x-segment-button--borderless
  .x-segment-button__item:hover:not(:disabled, .x-segment-button__item--checked) {
  background: var(--x-color-bg-hover);
  color: var(--x-color-fg-neutral-bold);
}
.x-segment-button--borderless .x-segment-button__item--checked {
  background: var(--x-color-effect-focus-primary);
  color: var(--x-color-fg-primary-bold);
  font-weight: 600;
}
.x-segment-button--borderless .x-segment-button__item:disabled {
  color: var(--x-color-fg-disabled);
}
</style>
