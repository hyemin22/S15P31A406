<script setup lang="ts">
import { computed } from 'vue'
import XIcon from './XIcon.vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

type CheckValue = string | number | boolean

const props = withDefaults(
  defineProps<{
    text?: string
    /** basic 사각(기본) · circle 원형 */
    shape?: 'basic' | 'circle'
    /** 일부만 선택된 상태(가로줄) */
    indeterminate?: boolean
    trueValue?: CheckValue
    falseValue?: CheckValue
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
  }>(),
  {
    text: undefined,
    shape: 'basic',
    indeterminate: false,
    trueValue: true,
    falseValue: false,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
  },
)

const model = defineModel<CheckValue | null | undefined>({ default: false })
const emit = defineEmits<{ change: [value: CheckValue] }>()

const checked = computed(() => model.value === props.trueValue)

// 검증은 "체크됨"만 값으로 봅니다. rules="required"는 체크해야 통과합니다.
const fieldModel = computed<CheckValue | null>({
  get: () => (checked.value ? props.trueValue : null),
  set: (value) => {
    model.value = value == null ? props.falseValue : value
  },
})
const { error, isReadonly, isDisabled, inputId } = useXField(props, fieldModel, () => null)

function onClick(event: MouseEvent) {
  if (isReadonly.value) event.preventDefault()
}

function onChange(event: Event) {
  const target = event.target as HTMLInputElement
  const next = target.checked ? props.trueValue : props.falseValue
  model.value = next
  emit('change', next)
}
</script>

<template>
  <span class="x-checkbox-wrap" :class="$attrs.class" :style="$attrs.style as string">
    <label
      class="x-checkbox"
      :class="[
        `x-checkbox--${shape}`,
        {
          'x-checkbox--checked': checked && !indeterminate,
          'x-checkbox--indeterminate': indeterminate,
          'x-checkbox--essential': essential && !isReadonly && !isDisabled,
          'x-checkbox--error': error,
          'x-checkbox--readonly': isReadonly,
          'x-checkbox--disabled': isDisabled,
        },
      ]"
    >
      <input
        :id="inputId"
        class="x-checkbox__input"
        type="checkbox"
        :checked="checked"
        :indeterminate="indeterminate"
        :disabled="isDisabled"
        :aria-readonly="isReadonly || undefined"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="essential || undefined"
        :aria-describedby="error ? `${inputId}-help` : undefined"
        v-bind="{ ...$attrs, class: undefined, style: undefined }"
        @click="onClick"
        @change="onChange"
      />
      <span class="x-checkbox__box" aria-hidden="true">
        <XIcon v-if="indeterminate" icon="minus" size="xs" />
        <XIcon v-else-if="checked" icon="check" size="xs" />
      </span>
      <span v-if="$slots.default || text" class="x-checkbox__text"
        ><slot>{{ text }}</slot></span
      >
    </label>
    <span v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">{{
      error
    }}</span>
  </span>
</template>

<style>
.x-checkbox-wrap {
  display: inline-flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.x-checkbox {
  --x-checkbox-border: var(--x-color-border-hover);
  --x-checkbox-bg: var(--x-color-bg-base);
  --x-checkbox-fg: var(--x-color-fg-primary-invert);
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm);
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  cursor: pointer;
  user-select: none;
}
/* 실제 input은 상자 위에 투명하게 겹쳐 키보드·화면 읽기 프로그램이 그대로 씁니다. */
.x-checkbox__input {
  position: absolute;
  top: 50%;
  left: 0;
  width: var(--x-size-base-xs);
  height: var(--x-size-base-xs);
  margin: 0;
  opacity: 0;
  transform: translateY(-50%);
  cursor: inherit;
}
.x-checkbox__box {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-xs);
  height: var(--x-size-base-xs);
  border: var(--x-border-width-control) solid var(--x-checkbox-border);
  border-radius: var(--x-radius-xs);
  background: var(--x-checkbox-bg);
  color: var(--x-checkbox-fg);
  transition:
    background-color 0.15s,
    border-color 0.15s;
}
.x-checkbox--circle .x-checkbox__box {
  border-radius: var(--x-radius-full);
}
.x-checkbox:hover .x-checkbox__box {
  --x-checkbox-border: var(--x-color-border-primary);
}
.x-checkbox__input:focus-visible + .x-checkbox__box {
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-checkbox--checked,
.x-checkbox--indeterminate {
  --x-checkbox-border: var(--x-color-border-primary);
  --x-checkbox-bg: var(--x-color-bg-primary);
}
.x-checkbox--essential {
  --x-checkbox-border: var(--x-color-border-warning);
  --x-checkbox-bg: var(--x-color-bg-warning-tint);
}
.x-checkbox--essential.x-checkbox--checked,
.x-checkbox--essential.x-checkbox--indeterminate {
  --x-checkbox-border: var(--x-color-border-primary);
  --x-checkbox-bg: var(--x-color-bg-primary);
}
.x-checkbox--error,
.x-checkbox--error:hover .x-checkbox__box {
  --x-checkbox-border: var(--x-color-border-error);
}
.x-checkbox--readonly {
  cursor: default;
}
.x-checkbox--readonly:hover .x-checkbox__box {
  --x-checkbox-border: var(--x-color-border-hover);
}
.x-checkbox--readonly.x-checkbox--checked:hover .x-checkbox__box,
.x-checkbox--readonly.x-checkbox--indeterminate:hover .x-checkbox__box {
  --x-checkbox-border: var(--x-color-border-primary);
}
.x-checkbox--disabled,
.x-checkbox--disabled:hover .x-checkbox__box {
  --x-checkbox-border: var(--x-color-border-base);
  --x-checkbox-bg: var(--x-color-bg-disabled);
  --x-checkbox-fg: var(--x-color-fg-disabled);
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-checkbox--disabled.x-checkbox--checked,
.x-checkbox--disabled.x-checkbox--indeterminate {
  --x-checkbox-bg: var(--x-color-bg-fill);
  --x-checkbox-border: var(--x-color-bg-fill);
}
.x-checkbox__text {
  min-width: 0;
  overflow-wrap: anywhere;
}
</style>
