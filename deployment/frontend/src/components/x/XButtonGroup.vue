<script setup lang="ts">
import XButton from './XButton.vue'

export interface XButtonGroupItem {
  text: string
  value: unknown
  icon?: string
  disabled?: boolean
}

withDefaults(
  defineProps<{
    items: XButtonGroupItem[]
    /** 묶음 전체 비활성 */
    disabled?: boolean
    size?: 'small' | 'medium'
    /** 이 저장소 추가: 묶음 이름(화면 읽기 프로그램용) */
    label?: string
  }>(),
  { disabled: false, size: 'medium', label: undefined },
)

const emit = defineEmits<{ click: [item: XButtonGroupItem] }>()
</script>

<template>
  <div class="x-button-group" role="group" :aria-label="label">
    <XButton
      v-for="(item, index) in items"
      :key="index"
      :text="item.text"
      :icon="item.icon"
      :size="size"
      :disabled="disabled || item.disabled"
      @click="emit('click', item)"
    />
  </div>
</template>

<style>
.x-button-group {
  display: inline-flex;
  flex: none;
  align-items: center;
}
.x-button-group > .x-button {
  position: relative;
  border-radius: 0;
}
.x-button-group > .x-button + .x-button {
  margin-left: calc(-1 * var(--x-border-width-control));
}
.x-button-group > .x-button:first-child {
  border-radius: var(--x-radius-sm) 0 0 var(--x-radius-sm);
}
.x-button-group > .x-button:last-child {
  border-radius: 0 var(--x-radius-sm) var(--x-radius-sm) 0;
}
.x-button-group > .x-button:only-child {
  border-radius: var(--x-radius-sm);
}
.x-button-group > .x-button:hover,
.x-button-group > .x-button:active {
  z-index: 1;
}
.x-button-group > .x-button:focus-visible {
  z-index: 2;
}
</style>
