<script setup lang="ts">
import { ref } from 'vue'
import { PopoverArrow, PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import XIconButton from './XIconButton.vue'

const props = withDefaults(
  defineProps<{
    /** 툴팁 내용 */
    text: string
    shape?: 'border' | 'solid' | 'borderless' | 'overlay'
    /** 마우스를 올려도 엽니다. */
    hover?: boolean
    icon?: string
    size?: 'xsmall' | 'small' | 'medium'
    /** 툴팁 위치 */
    direction?: 'top' | 'bottom' | 'left' | 'right'
    light?: boolean
    /** 버튼 이름. 기본 '도움말' */
    label?: string
  }>(),
  {
    shape: 'borderless',
    hover: false,
    icon: 'help-circle',
    size: 'small',
    direction: 'top',
    light: false,
    label: '도움말',
  },
)

const open = ref(false)

function onEnter() {
  if (props.hover) open.value = true
}
function onLeave() {
  if (props.hover) open.value = false
}
</script>

<template>
  <PopoverRoot v-model:open="open">
    <PopoverTrigger as-child>
      <span class="x-tooltip-button" @pointerenter="onEnter" @pointerleave="onLeave">
        <slot name="anchor">
          <XIconButton :icon="icon" :shape="shape" :size="size" :label="label" />
        </slot>
      </span>
    </PopoverTrigger>
    <PopoverPortal>
      <PopoverContent
        class="x-tooltip"
        :class="{ 'x-tooltip--light': light }"
        :side="direction"
        :side-offset="6"
        role="tooltip"
        @open-auto-focus.prevent
      >
        {{ text }}
        <PopoverArrow class="x-tooltip__arrow" :width="10" :height="5" />
      </PopoverContent>
    </PopoverPortal>
  </PopoverRoot>
</template>

<style>
.x-tooltip-button {
  display: inline-flex;
}
.x-tooltip {
  z-index: 80;
  max-width: 320px;
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-fg-base);
  color: var(--x-color-bg-secondary);
  font-size: 13px;
  line-height: 20px;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.x-tooltip--light {
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
}
.x-tooltip__arrow {
  fill: var(--x-color-fg-base);
}
.x-tooltip--light .x-tooltip__arrow {
  fill: var(--x-color-bg-base);
}
</style>
