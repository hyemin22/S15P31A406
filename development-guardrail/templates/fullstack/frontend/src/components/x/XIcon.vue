<script setup lang="ts">
import { computed } from 'vue'
import { resolveIcon, SOLID_INVERT } from './icons'

type IconSize = 'xs' | 'sm' | 'sm-md' | 'md' | 'lg' | 'xl' | '2xl' | '3xl' | '6xl'

const props = withDefaults(
  defineProps<{
    /** ICONS.md의 이름. 예: search-md, star-01_solid */
    icon: string
    size?: IconSize
    /** 화면 읽기 프로그램에 읽힐 이름. 없으면 장식으로 숨깁니다. */
    label?: string
    spin?: boolean
  }>(),
  { size: 'sm', label: undefined, spin: false },
)

const resolved = computed(() => resolveIcon(props.icon))
const spinning = computed(() => props.spin || /^loading-0\d$/.test(resolved.value?.base ?? ''))

if (import.meta.env.DEV && !resolveIcon(props.icon)) {
  console.warn(`[x-icon] 대응표에 없는 아이콘 이름입니다: ${props.icon}`)
}
</script>

<template>
  <span
    class="x-icon"
    :class="{
      'x-icon--solid': resolved?.solid && !SOLID_INVERT.has(resolved.base),
      'x-icon--solid-invert': resolved?.solid && SOLID_INVERT.has(resolved.base),
      'x-icon--spin': spinning,
    }"
    :style="{ '--x-icon-size': `var(--x-size-icon-${size})` }"
    :role="label ? 'img' : undefined"
    :aria-label="label"
    :aria-hidden="label ? undefined : 'true'"
    :data-icon="icon"
  >
    <component :is="resolved.component" v-if="resolved" :stroke-width="2" aria-hidden="true" />
  </span>
</template>

<style>
.x-icon {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-icon-size);
  height: var(--x-icon-size);
  line-height: 0;
}
.x-icon > svg {
  width: 100%;
  height: 100%;
}
.x-icon--solid > svg {
  fill: currentColor;
}
.x-icon--solid-invert > svg > :first-child {
  fill: currentColor;
}
.x-icon--solid-invert > svg > :not(:first-child) {
  stroke: var(--x-color-bg-base);
}
.x-icon--spin > svg {
  animation: x-spin 1s linear infinite;
}
</style>
