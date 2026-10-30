<script setup lang="ts">
import { computed } from 'vue'
import XIcon from './XIcon.vue'
import type { XBadgeColor } from './shared'

const props = withDefaults(
  defineProps<{
    size?: 'xsmall' | 'small' | 'medium'
    /** On은 `{icon}_solid`, Off는 `{icon}`으로 그립니다. */
    icon?: string
    /** On·Off 아이콘을 따로 정할 때 */
    positiveIcon?: string
    negativeIcon?: string
    positiveColor?: XBadgeColor
    negativeColor?: XBadgeColor
    disabled?: boolean
    /** 아이콘만 있으므로 이름을 꼭 줍니다. 예: '즐겨찾기' */
    label: string
  }>(),
  {
    size: 'medium',
    icon: 'star-01',
    positiveIcon: undefined,
    negativeIcon: undefined,
    positiveColor: 'challenge',
    negativeColor: 'disabled',
    disabled: false,
  },
)

const model = defineModel<boolean>({ default: false })
const emit = defineEmits<{ change: [value: boolean] }>()

const COLOR: Record<XBadgeColor, string> = {
  primary: 'var(--x-color-fg-primary)',
  neutral: 'var(--x-color-fg-neutral)',
  info: 'var(--x-color-badge-info-fg)',
  success: 'var(--x-color-fg-success)',
  warning: 'var(--x-color-fg-warning)',
  error: 'var(--x-color-fg-error)',
  serious: 'var(--x-color-fg-serious)',
  challenge: 'var(--x-color-fg-challenge)',
  disabled: 'var(--x-color-fg-disabled)',
}

const currentIcon = computed(() =>
  model.value ? (props.positiveIcon ?? `${props.icon}_solid`) : (props.negativeIcon ?? props.icon),
)
const color = computed(() => COLOR[model.value ? props.positiveColor : props.negativeColor])
const iconSize = computed(() => (props.size === 'medium' ? 'sm-md' : 'sm'))

function toggle() {
  if (props.disabled) return
  model.value = !model.value
  emit('change', model.value)
}
</script>

<template>
  <button
    type="button"
    class="x-toggle-button"
    :class="[`x-toggle-button--${size}`, { 'x-toggle-button--disabled': disabled }]"
    :style="{ '--x-toggle-button-fg': color }"
    :aria-pressed="model"
    :aria-label="label"
    :title="label"
    :disabled="disabled"
    @click="toggle"
  >
    <XIcon :icon="currentIcon" :size="iconSize" />
  </button>
</template>

<style>
.x-toggle-button {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-toggle-button-fg);
  cursor: pointer;
  transition:
    background-color 0.15s,
    color 0.15s;
}
.x-toggle-button:hover:not(:disabled) {
  background: var(--x-color-bg-hover);
}
.x-toggle-button:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-toggle-button--small {
  width: var(--x-size-base-sm);
  height: var(--x-size-base-sm);
}
.x-toggle-button--xsmall {
  width: var(--x-size-base-xs-sm);
  height: var(--x-size-base-xs-sm);
}
.x-toggle-button--disabled {
  opacity: var(--x-opacity-disabled);
  cursor: not-allowed;
}
</style>
