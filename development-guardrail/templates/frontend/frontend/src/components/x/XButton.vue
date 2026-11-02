<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import XIcon from './XIcon.vue'
import type { XButtonColor } from './shared'

const props = withDefaults(
  defineProps<{
    text?: string
    shape?: 'border' | 'solid' | 'borderless' | 'hyperlink'
    color?: XButtonColor
    size?: 'small' | 'medium'
    rounded?: boolean
    /** 글자 앞 아이콘 (ICONS.md 이름) */
    icon?: string
    /** 글자 뒤 아이콘 */
    trailingIcon?: string
    disabled?: boolean
    type?: 'button' | 'submit' | 'reset'
    /** 이 저장소 추가: 화면 이동 버튼. 주어지면 RouterLink로 그립니다. */
    to?: RouteLocationRaw
    /** 이 저장소 추가: 외부 주소로 가는 버튼 */
    href?: string
    target?: string
  }>(),
  {
    text: undefined,
    shape: 'border',
    color: 'neutral',
    size: 'medium',
    rounded: false,
    icon: undefined,
    trailingIcon: undefined,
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
</script>

<template>
  <component
    :is="tag"
    v-bind="linkAttrs"
    class="x-button"
    :class="[
      `x-button--${shape}`,
      `x-button--${color}`,
      `x-button--${size}`,
      { 'x-button--rounded': rounded, 'x-button--has-icon': icon, 'x-button--disabled': disabled },
    ]"
    :aria-disabled="disabled || undefined"
    @click="!disabled && $emit('click', $event)"
  >
    <XIcon v-if="icon" :icon="icon" size="sm" />
    <span v-if="$slots.default || text" class="x-button__text"><slot>{{ text }}</slot></span>
    <XIcon v-if="trailingIcon" :icon="trailingIcon" size="sm" />
  </component>
</template>

<style>
.x-button {
  --x-button-fg: var(--x-color-fg-neutral-bold);
  --x-button-border: #0000004d;
  --x-button-bg: var(--x-color-bg-base);
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-xs);
  height: var(--x-size-base-sm-md);
  padding: 0 var(--x-spacing-md);
  border: var(--x-border-width-control) solid var(--x-button-border);
  border-radius: var(--x-radius-sm);
  background: var(--x-button-bg);
  color: var(--x-button-fg);
  font-size: 13px;
  font-weight: 600;
  line-height: 20px;
  white-space: nowrap;
  cursor: pointer;
  user-select: none;
  transition:
    background-color 0.15s,
    border-color 0.15s,
    color 0.15s;
}
.x-button:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-button__text {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.x-button--small {
  padding: 0 var(--x-spacing-sm);
  font-weight: 500;
}
.x-button--has-icon {
  padding-left: var(--x-spacing-sm);
}
.x-button--rounded {
  border-radius: var(--x-radius-full);
}

/* border */
.x-button--border:hover:not(:disabled) {
  background: #f1f1f1;
}
.x-button--border:active:not(:disabled) {
  --x-button-border: #000000b3;
}
.x-button--border.x-button--primary {
  --x-button-fg: var(--x-color-fg-primary);
  --x-button-border: var(--x-color-border-primary);
  padding: 0 15px;
}
.x-button--border.x-button--primary.x-button--has-icon {
  padding-left: var(--x-spacing-sm);
}
.x-button--border.x-button--primary:active:not(:disabled) {
  --x-button-fg: var(--x-color-bg-primary-active);
  --x-button-border: var(--x-color-bg-primary-active);
}
.x-button--border.x-button--error {
  --x-button-fg: var(--x-color-fg-error);
  --x-button-border: var(--x-color-border-error);
}
.x-button--border.x-button--warning {
  --x-button-fg: var(--x-color-fg-warning);
  --x-button-border: var(--x-color-border-warning);
}
.x-button--border.x-button--success {
  --x-button-fg: var(--x-color-fg-success);
  --x-button-border: var(--x-color-border-success);
}

/* solid */
.x-button--solid {
  --x-button-border: transparent;
  padding: 0 var(--x-spacing-lg-xl);
}
.x-button--solid.x-button--has-icon {
  padding-left: var(--x-spacing-md);
}
.x-button--solid.x-button--small {
  padding: 0 var(--x-spacing-md);
}
.x-button--solid.x-button--primary {
  --x-button-bg: var(--x-color-bg-primary);
  --x-button-fg: var(--x-color-fg-primary-invert);
}
.x-button--solid.x-button--primary:hover:not(:disabled) {
  --x-button-bg: var(--x-color-bg-primary-hover);
}
.x-button--solid.x-button--primary:active:not(:disabled) {
  --x-button-bg: var(--x-color-bg-primary-active);
}
.x-button--solid.x-button--neutral {
  --x-button-bg: var(--x-color-fg-neutral-bold);
  --x-button-fg: var(--x-color-fg-primary-invert);
}
.x-button--solid.x-button--neutral:hover:not(:disabled) {
  --x-button-bg: #000000;
}
.x-button--solid.x-button--error {
  --x-button-bg: var(--x-color-fg-error);
  --x-button-fg: var(--x-color-fg-primary-invert);
}
.x-button--solid.x-button--warning {
  --x-button-bg: var(--x-color-bg-warning);
  --x-button-fg: var(--x-color-fg-neutral-bold);
}
.x-button--solid.x-button--warning:hover:not(:disabled) {
  --x-button-bg: var(--x-color-bg-warning-hover);
}
.x-button--solid.x-button--success {
  --x-button-bg: var(--x-color-fg-success);
  --x-button-fg: var(--x-color-fg-primary-invert);
}
.x-button--solid:not(.x-button--neutral, .x-button--warning, .x-button--primary):hover:not(:disabled) {
  filter: brightness(0.92);
}

/* borderless */
.x-button--borderless {
  --x-button-border: transparent;
  --x-button-bg: transparent;
}
.x-button--borderless:hover:not(:disabled) {
  --x-button-bg: var(--x-color-bg-hover);
}
.x-button--borderless.x-button--primary {
  --x-button-fg: var(--x-color-fg-primary);
}
.x-button--borderless.x-button--error {
  --x-button-fg: var(--x-color-fg-error);
}
.x-button--borderless.x-button--warning {
  --x-button-fg: var(--x-color-badge-warning-fg);
}
.x-button--borderless.x-button--success {
  --x-button-fg: var(--x-color-fg-success);
}

/* hyperlink */
.x-button--hyperlink {
  --x-button-border: transparent;
  --x-button-bg: transparent;
  --x-button-fg: var(--x-color-fg-link);
  height: auto;
  padding: 0;
  font-size: 14px;
  font-weight: 400;
  text-decoration: underline;
  text-underline-offset: 2px;
}
.x-button--hyperlink.x-button--has-icon {
  padding-left: 0;
}

/* disabled */
.x-button--disabled,
.x-button--disabled:hover,
.x-button--disabled:active {
  --x-button-fg: var(--x-color-fg-neutral-disabled);
  --x-button-border: var(--x-color-fg-neutral-disabled);
  cursor: not-allowed;
  filter: none;
}
.x-button--disabled.x-button--borderless,
.x-button--disabled.x-button--hyperlink {
  --x-button-border: transparent;
  --x-button-bg: transparent;
}
.x-button--disabled.x-button--hyperlink {
  --x-button-fg: var(--x-color-fg-disabled);
}
.x-button--disabled.x-button--solid {
  --x-button-bg: var(--x-color-bg-fill);
  --x-button-fg: var(--x-color-fg-disabled);
  --x-button-border: transparent;
}
</style>
