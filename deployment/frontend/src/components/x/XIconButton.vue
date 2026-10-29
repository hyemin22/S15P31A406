<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import XIcon from './XIcon.vue'
import type { XButtonColor } from './shared'

const props = withDefaults(
  defineProps<{
    icon: string
    shape?: 'border' | 'solid' | 'borderless' | 'overlay'
    color?: XButtonColor
    size?: 'xsmall' | 'small' | 'medium'
    rounded?: boolean
    disabled?: boolean
    /** 아이콘만 있으므로 화면 읽기 프로그램과 툴팁에 쓸 이름을 꼭 줍니다. */
    label: string
    type?: 'button' | 'submit' | 'reset'
    /** 이 저장소 추가: 화면 이동 버튼 */
    to?: RouteLocationRaw
    href?: string
    target?: string
  }>(),
  {
    shape: 'border',
    color: 'neutral',
    size: 'medium',
    rounded: false,
    disabled: false,
    type: 'button',
    to: undefined,
    href: undefined,
    target: undefined,
  },
)

defineEmits<{ click: [event: MouseEvent] }>()

const tag = computed(() => {
  if (props.disabled) return 'button'
  if (props.to) return RouterLink
  if (props.href) return 'a'
  return 'button'
})

const linkAttrs = computed(() => {
  if (props.disabled) return { type: props.type, disabled: true }
  if (props.to) return { to: props.to, target: props.target }
  if (props.href)
    return {
      href: props.href,
      target: props.target,
      rel: props.target === '_blank' ? 'noopener noreferrer' : undefined,
    }
  return { type: props.type }
})

const iconSize = computed(() => (props.size === 'medium' ? 'sm-md' : 'sm'))
</script>

<template>
  <component
    :is="tag"
    v-bind="linkAttrs"
    class="x-icon-button"
    :class="[
      `x-icon-button--${shape}`,
      `x-icon-button--${color}`,
      `x-icon-button--${size}`,
      { 'x-icon-button--rounded': rounded, 'x-icon-button--disabled': disabled },
    ]"
    :aria-label="label"
    :title="label"
    :aria-disabled="disabled || undefined"
    @click="!disabled && $emit('click', $event)"
  >
    <XIcon :icon="icon" :size="iconSize" />
    <slot />
  </component>
</template>

<style>
.x-icon-button {
  --x-icon-button-fg: var(--x-color-fg-neutral-bold);
  --x-icon-button-border: #0000004d;
  --x-icon-button-bg: var(--x-color-bg-base);
  position: relative;
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
  padding: 0;
  border: var(--x-border-width-control) solid var(--x-icon-button-border);
  border-radius: var(--x-radius-sm);
  background: var(--x-icon-button-bg);
  color: var(--x-icon-button-fg);
  cursor: pointer;
  transition:
    background-color 0.15s,
    color 0.15s;
}
.x-icon-button:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-icon-button--small {
  width: var(--x-size-base-sm);
  height: var(--x-size-base-sm);
}
.x-icon-button--xsmall {
  width: var(--x-size-base-xs-sm);
  height: var(--x-size-base-xs-sm);
}
.x-icon-button--rounded {
  border-radius: var(--x-radius-full);
}
.x-icon-button--border:hover {
  background: #f1f1f1;
}
.x-icon-button--border.x-icon-button--primary {
  --x-icon-button-fg: var(--x-color-fg-primary);
  --x-icon-button-border: var(--x-color-border-primary);
}
.x-icon-button--border.x-icon-button--error {
  --x-icon-button-fg: var(--x-color-fg-error);
  --x-icon-button-border: var(--x-color-border-error);
}
.x-icon-button--solid {
  --x-icon-button-border: transparent;
  --x-icon-button-bg: var(--x-color-bg-primary);
  --x-icon-button-fg: var(--x-color-fg-primary-invert);
}
.x-icon-button--solid:hover {
  --x-icon-button-bg: var(--x-color-bg-primary-hover);
}
.x-icon-button--borderless {
  --x-icon-button-border: transparent;
  --x-icon-button-bg: transparent;
  --x-icon-button-fg: var(--x-color-fg-neutral);
}
.x-icon-button--borderless:hover {
  --x-icon-button-bg: var(--x-color-bg-hover);
  --x-icon-button-fg: var(--x-color-fg-neutral-bold);
}
.x-icon-button--borderless.x-icon-button--primary {
  --x-icon-button-fg: var(--x-color-fg-primary);
}
.x-icon-button--borderless.x-icon-button--error {
  --x-icon-button-fg: var(--x-color-fg-error);
}
.x-icon-button--borderless.x-icon-button--warning {
  --x-icon-button-fg: var(--x-color-fg-challenge);
}
.x-icon-button--borderless.x-icon-button--success {
  --x-icon-button-fg: var(--x-color-fg-success);
}
.x-icon-button--overlay {
  --x-icon-button-border: transparent;
  --x-icon-button-bg: #00000080;
  --x-icon-button-fg: var(--x-color-fg-primary-invert);
}
.x-icon-button--overlay:hover {
  --x-icon-button-bg: #000000b3;
}
.x-icon-button--disabled,
.x-icon-button--disabled:hover {
  --x-icon-button-fg: var(--x-color-fg-neutral-disabled);
  --x-icon-button-border: var(--x-color-fg-neutral-disabled);
  cursor: not-allowed;
}
.x-icon-button--disabled.x-icon-button--borderless,
.x-icon-button--disabled.x-icon-button--overlay {
  --x-icon-button-border: transparent;
  --x-icon-button-bg: transparent;
}
.x-icon-button--disabled.x-icon-button--solid {
  --x-icon-button-bg: var(--x-color-bg-fill);
  --x-icon-button-fg: var(--x-color-fg-disabled);
  --x-icon-button-border: transparent;
}
</style>
