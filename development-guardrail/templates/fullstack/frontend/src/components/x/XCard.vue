<script setup lang="ts">
const props = withDefaults(
  defineProps<{
    /** 회색 배경 카드. clickable과 함께 쓰지 않습니다. */
    solid?: boolean
    clickable?: boolean
    /** clickable일 때만 의미가 있습니다. */
    disabled?: boolean
  }>(),
  { solid: false, clickable: false, disabled: false },
)

const emit = defineEmits<{ click: [event: MouseEvent | KeyboardEvent] }>()

if (import.meta.env.DEV && props.solid && props.clickable) {
  console.warn('[x-card] solid와 clickable은 함께 쓸 수 없습니다.')
}

function activate(event: MouseEvent | KeyboardEvent) {
  if (props.clickable && !props.disabled) emit('click', event)
}
</script>

<template>
  <div
    class="x-card"
    :class="{
      'x-card--solid': solid && !clickable,
      'x-card--clickable': clickable,
      'x-card--disabled': clickable && disabled,
    }"
    :role="clickable ? 'button' : undefined"
    :tabindex="clickable && !disabled ? 0 : undefined"
    :aria-disabled="clickable && disabled ? 'true' : undefined"
    @click="activate"
    @keydown.enter.prevent="activate"
    @keydown.space.prevent="activate"
  >
    <slot />
  </div>
</template>

<style>
.x-card {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.x-card--solid {
  border-color: transparent;
  background: var(--x-color-bg-secondary);
}
.x-card--clickable {
  cursor: pointer;
  transition:
    border-color 0.15s,
    background-color 0.15s;
}
.x-card--clickable:hover {
  border-color: var(--x-color-border-primary);
}
.x-card--clickable:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-card--disabled,
.x-card--disabled:hover {
  border-color: var(--x-color-border-secondary);
  background: var(--x-color-bg-disabled);
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
</style>
