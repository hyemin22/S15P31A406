<script setup lang="ts">
import { computed } from 'vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    text?: string
    /** 이 라디오를 고르면 모델에 들어갈 값 */
    value: unknown
    /** 이미 고른 라디오를 다시 누르면 선택을 풉니다. */
    toggle?: boolean
    /** 이 저장소 추가: 글자 아래 보조 설명 */
    description?: string
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
  }>(),
  {
    text: undefined,
    toggle: false,
    description: undefined,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
  },
)

const model = defineModel<unknown>()
const emit = defineEmits<{ change: [value: unknown] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => undefined)
const checked = computed(() => model.value === props.value)

const ARROW_KEYS = ['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight']

function onKeydown(event: KeyboardEvent) {
  // readonly에서는 화살표로 선택이 옮겨 가지 않게 막습니다.
  if (isReadonly.value && ARROW_KEYS.includes(event.key)) event.preventDefault()
}

function onClick(event: MouseEvent) {
  if (isReadonly.value) {
    event.preventDefault()
    return
  }
  if (props.toggle && checked.value) {
    model.value = undefined
    emit('change', undefined)
  }
}

function onChange(event: Event) {
  if (isReadonly.value) return
  if ((event.target as HTMLInputElement).checked) {
    model.value = props.value
    emit('change', props.value)
  }
}
</script>

<template>
  <span class="x-radio-wrap" :class="$attrs.class" :style="$attrs.style as string">
    <label
      class="x-radio"
      :class="{
        'x-radio--checked': checked,
        'x-radio--essential': essential && !isReadonly && !isDisabled,
        'x-radio--error': error,
        'x-radio--readonly': isReadonly,
        'x-radio--disabled': isDisabled,
      }"
    >
      <input
        :id="inputId"
        class="x-radio__input"
        type="radio"
        :checked="checked"
        :disabled="isDisabled"
        :aria-readonly="isReadonly || undefined"
        :aria-invalid="error ? 'true' : undefined"
        :aria-describedby="description ? `${inputId}-desc` : undefined"
        v-bind="{ ...$attrs, class: undefined, style: undefined }"
        @keydown="onKeydown"
        @click="onClick"
        @change="onChange"
      />
      <span class="x-radio__mark" aria-hidden="true" />
      <span v-if="$slots.default || text || description" class="x-radio__body">
        <span class="x-radio__text"
          ><slot>{{ text }}</slot></span
        >
        <span v-if="description" :id="`${inputId}-desc`" class="x-radio__description">{{
          description
        }}</span>
      </span>
    </label>
    <span v-if="error" class="x-helper-text x-helper-text--error">{{ error }}</span>
  </span>
</template>

<style>
.x-radio-wrap {
  display: inline-flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.x-radio {
  --x-radio-border: var(--x-color-border-hover);
  --x-radio-bg: var(--x-color-bg-base);
  --x-radio-dot: transparent;
  position: relative;
  display: inline-flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm);
  padding: var(--x-spacing-2xs) 0;
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  cursor: pointer;
  user-select: none;
}
.x-radio__input {
  position: absolute;
  top: var(--x-spacing-2xs);
  left: 0;
  width: var(--x-size-base-xs);
  height: var(--x-size-base-xs);
  margin: var(--x-spacing-2xs) 0 0;
  opacity: 0;
  cursor: inherit;
}
.x-radio__mark {
  position: relative;
  flex: none;
  width: var(--x-size-base-xs);
  height: var(--x-size-base-xs);
  margin-top: var(--x-spacing-2xs);
  border: var(--x-border-width-control) solid var(--x-radio-border);
  border-radius: var(--x-radius-full);
  background: var(--x-radio-bg);
  transition: border-color 0.15s;
}
.x-radio__mark::after {
  content: '';
  position: absolute;
  inset: 3px;
  border-radius: var(--x-radius-full);
  background: var(--x-radio-dot);
}
.x-radio:hover .x-radio__mark {
  --x-radio-border: var(--x-color-border-primary);
}
.x-radio__input:focus-visible + .x-radio__mark {
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-radio--checked {
  --x-radio-border: var(--x-color-border-primary);
  --x-radio-dot: var(--x-color-bg-primary);
}
.x-radio--essential {
  --x-radio-bg: var(--x-color-bg-warning-tint);
}
.x-radio--essential:not(.x-radio--checked) {
  --x-radio-border: var(--x-color-border-warning);
}
.x-radio--error,
.x-radio--error:hover .x-radio__mark {
  --x-radio-border: var(--x-color-border-error);
}
.x-radio--readonly {
  cursor: default;
}
.x-radio--readonly:not(.x-radio--checked):hover .x-radio__mark {
  --x-radio-border: var(--x-color-border-hover);
}
.x-radio--disabled,
.x-radio--disabled:hover .x-radio__mark {
  --x-radio-border: var(--x-color-border-base);
  --x-radio-bg: var(--x-color-bg-disabled);
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-radio--disabled.x-radio--checked {
  --x-radio-dot: var(--x-color-fg-disabled);
}
.x-radio__body {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.x-radio__text {
  overflow-wrap: anywhere;
}
.x-radio__description {
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  line-height: 18px;
  overflow-wrap: anywhere;
}
.x-radio--disabled .x-radio__description {
  color: var(--x-color-fg-disabled);
}
</style>
