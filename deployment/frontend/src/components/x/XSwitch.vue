<script setup lang="ts">
import { computed } from 'vue'
import { useXField } from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    /** 버튼 옆 글자. default 슬롯으로도 줍니다. */
    text?: string
    /** 버튼 안에 ON/OFF 글자를 넣습니다(xlarge 크기). */
    labeled?: boolean
    msgOnLabel?: string
    msgOffLabel?: string
    /** medium 높이 20px(기본) · xlarge 28px */
    size?: 'medium' | 'xlarge'
    readonly?: boolean
    disabled?: boolean
  }>(),
  {
    text: undefined,
    labeled: false,
    msgOnLabel: 'ON',
    msgOffLabel: 'OFF',
    size: 'medium',
    readonly: false,
    disabled: false,
  },
)

const model = defineModel<boolean>({ default: false })
const emit = defineEmits<{ change: [value: boolean] }>()

const { isReadonly, isDisabled, inputId } = useXField(props, model, () => false)
const resolvedSize = computed(() => (props.labeled ? 'xlarge' : props.size))

function toggle() {
  if (isReadonly.value || isDisabled.value) return
  const next = !model.value
  model.value = next
  emit('change', next)
}
</script>

<template>
  <label
    class="x-switch"
    :class="[
      `x-switch--${resolvedSize}`,
      {
        'x-switch--on': model,
        'x-switch--labeled': labeled,
        'x-switch--readonly': isReadonly,
        'x-switch--disabled': isDisabled,
      },
      $attrs.class,
    ]"
    :style="$attrs.style as string"
  >
    <button
      :id="inputId"
      v-bind="{ ...$attrs, class: undefined, style: undefined }"
      type="button"
      role="switch"
      class="x-switch__track"
      :aria-checked="model ? 'true' : 'false'"
      :aria-readonly="isReadonly || undefined"
      :disabled="isDisabled"
      @click="toggle"
    >
      <span v-if="labeled" class="x-switch__label" aria-hidden="true">{{
        model ? msgOnLabel : msgOffLabel
      }}</span>
      <span class="x-switch__thumb" aria-hidden="true" />
    </button>
    <span v-if="$slots.default || text" class="x-switch__text"
      ><slot>{{ text }}</slot></span
    >
  </label>
</template>

<style>
.x-switch {
  --x-switch-height: var(--x-size-base-xs-sm);
  --x-switch-width: 36px;
  --x-switch-bg: var(--x-color-fg-disabled);
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  cursor: pointer;
  user-select: none;
}
.x-switch--xlarge {
  --x-switch-height: var(--x-size-base-sm-md);
  --x-switch-width: 52px;
}
.x-switch--labeled {
  --x-switch-width: 60px;
}
.x-switch--on {
  --x-switch-bg: var(--x-color-bg-primary);
}
.x-switch--readonly {
  cursor: default;
}
.x-switch--disabled {
  --x-switch-bg: var(--x-color-bg-fill);
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-switch__track {
  position: relative;
  display: inline-flex;
  flex: none;
  align-items: center;
  width: var(--x-switch-width);
  height: var(--x-switch-height);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-full);
  background: var(--x-switch-bg);
  cursor: inherit;
  transition: background-color 0.15s;
}
.x-switch__track:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-switch__thumb {
  position: absolute;
  top: var(--x-spacing-2xs);
  left: var(--x-spacing-2xs);
  width: calc(var(--x-switch-height) - var(--x-spacing-xs));
  height: calc(var(--x-switch-height) - var(--x-spacing-xs));
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
  transition: transform 0.15s;
}
.x-switch--on .x-switch__thumb {
  transform: translateX(calc(var(--x-switch-width) - var(--x-switch-height)));
}
.x-switch__label {
  width: 100%;
  padding: 0 var(--x-spacing-sm) 0 calc(var(--x-switch-height) + var(--x-spacing-2xs));
  color: var(--x-color-fg-primary-invert);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  text-align: center;
}
.x-switch--on .x-switch__label {
  padding: 0 calc(var(--x-switch-height) + var(--x-spacing-2xs)) 0 var(--x-spacing-sm);
}
.x-switch--disabled .x-switch__label {
  color: var(--x-color-fg-disabled);
}
</style>
