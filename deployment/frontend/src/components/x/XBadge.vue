<script setup lang="ts">
import { computed } from 'vue'
import type { XBadgeColor } from './shared'

const props = withDefaults(
  defineProps<{
    text?: string
    color?: XBadgeColor
    /** status: 알약형(기본), dot: 색 점 + 글자 */
    shape?: 'status' | 'dot'
    /** 사내 예제와 같은 단축형 */
    status?: boolean
    dot?: boolean
    /** 이 저장소 추가: 표 안에서 쓰는 작은 배지 */
    size?: 'small' | 'medium'
  }>(),
  {
    text: undefined,
    color: 'neutral',
    shape: undefined,
    status: false,
    dot: false,
    size: 'medium',
  },
)

const resolvedShape = computed(() => props.shape ?? (props.dot ? 'dot' : 'status'))
</script>

<template>
  <span class="x-badge" :class="[`x-badge--${resolvedShape}`, `x-badge--${color}`, `x-badge--${size}`]">
    <span v-if="resolvedShape === 'dot'" class="x-badge__dot" aria-hidden="true" />
    <slot>{{ text }}</slot>
  </span>
</template>

<style>
.x-badge {
  --x-badge-fg: var(--x-color-badge-neutral-fg);
  --x-badge-bg: var(--x-color-badge-neutral-bg);
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-xs);
  max-width: 100%;
  font-size: 13px;
  font-weight: 600;
  line-height: 20px;
  white-space: nowrap;
}
.x-badge--status {
  height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-xs) 10px;
  border-radius: var(--x-radius-full);
  background: var(--x-badge-bg);
  color: var(--x-badge-fg);
}
.x-badge--status.x-badge--small {
  height: 22px;
  padding: 1px var(--x-spacing-sm);
  font-size: 12px;
  line-height: 18px;
}
.x-badge--dot {
  color: var(--x-color-fg-base);
  font-weight: 500;
}
.x-badge__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--x-radius-full);
  background: var(--x-badge-fg);
}
.x-badge--primary {
  --x-badge-fg: var(--x-color-fg-primary-bold);
  --x-badge-bg: var(--x-color-bg-primary-tint);
}
.x-badge--info {
  --x-badge-fg: var(--x-color-badge-info-fg);
  --x-badge-bg: var(--x-color-badge-info-bg);
}
.x-badge--success {
  --x-badge-fg: var(--x-color-badge-success-fg);
  --x-badge-bg: var(--x-color-badge-success-bg);
}
.x-badge--warning {
  --x-badge-fg: var(--x-color-badge-warning-fg);
  --x-badge-bg: var(--x-color-badge-warning-bg);
}
.x-badge--error {
  --x-badge-fg: var(--x-color-badge-error-fg);
  --x-badge-bg: var(--x-color-badge-error-bg);
}
.x-badge--serious {
  --x-badge-fg: var(--x-color-badge-serious-fg);
  --x-badge-bg: var(--x-color-badge-serious-bg);
}
.x-badge--challenge {
  --x-badge-fg: var(--x-color-badge-challenge-fg);
  --x-badge-bg: var(--x-color-badge-challenge-bg);
}
.x-badge--disabled {
  --x-badge-fg: var(--x-color-badge-disabled-fg);
  --x-badge-bg: var(--x-color-badge-disabled-bg);
}
.x-badge--dot.x-badge--warning .x-badge__dot {
  background: var(--x-color-bg-warning);
}
.x-badge--dot.x-badge--success .x-badge__dot {
  background: var(--x-color-bg-success);
}
</style>
