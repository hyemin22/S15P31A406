<script setup lang="ts">
import { computed } from 'vue'
import { gapValue } from './shared'

type DividerSize = 'small' | 'medium' | 'large' | 'xlarge'

const props = withDefaults(
  defineProps<{
    /** 선 굵기: small·medium 1px, large 2px, xlarge 4px */
    size?: DividerSize
    /** horizontal: 가로 선, vertical: 부모 높이만큼 세로 선, inlined: 글자 줄 안 짧은 세로 선 */
    direction?: 'horizontal' | 'vertical' | 'inlined'
    /** 가로 선 가운데 글자 */
    text?: string
    /** 선 위아래(세로 선은 좌우) 여백: small 8 · medium 12 · large 16 · xlarge 24 */
    padding?: 'none' | DividerSize
  }>(),
  { size: 'small', direction: 'horizontal', text: undefined, padding: 'none' },
)

const WIDTH: Record<DividerSize, string> = {
  small: 'var(--x-border-width-md)',
  medium: 'var(--x-border-width-md)',
  large: 'var(--x-border-width-lg)',
  xlarge: 'var(--x-border-width-xl)',
}

const style = computed(() => ({
  '--x-divider-width': WIDTH[props.size],
  '--x-divider-padding': gapValue(props.padding),
}))

const orientation = computed(() => (props.direction === 'horizontal' ? 'horizontal' : 'vertical'))
const withText = computed(() => props.direction === 'horizontal' && !!props.text)
</script>

<template>
  <div
    class="x-divider"
    :class="[`x-divider--${direction}`, { 'x-divider--text': withText }]"
    :style="style"
    role="separator"
    :aria-orientation="orientation"
    :aria-label="withText ? text : undefined"
  >
    <span v-if="withText" class="x-divider__text" aria-hidden="true">{{ text }}</span>
  </div>
</template>

<style>
.x-divider {
  --x-divider-color: var(--x-color-border-divider);
  flex: none;
}
.x-divider--horizontal {
  width: 100%;
  height: var(--x-divider-width);
  margin: var(--x-divider-padding) 0;
  background: var(--x-divider-color);
}
.x-divider--vertical {
  align-self: stretch;
  width: var(--x-divider-width);
  min-height: 1em;
  margin: 0 var(--x-divider-padding);
  background: var(--x-divider-color);
}
.x-divider--inlined {
  display: inline-block;
  width: var(--x-divider-width);
  height: var(--x-size-base-2xs);
  margin: 0 var(--x-divider-padding);
  background: var(--x-divider-color);
  vertical-align: middle;
}
.x-divider--text {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  height: auto;
  background: none;
}
.x-divider--text::before,
.x-divider--text::after {
  content: '';
  flex: 1 1 0%;
  height: var(--x-divider-width);
  background: var(--x-divider-color);
}
.x-divider__text {
  flex: none;
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  line-height: 20px;
}
</style>
