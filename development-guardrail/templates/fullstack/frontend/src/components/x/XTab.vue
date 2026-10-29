<script setup lang="ts">
import { computed, inject, onBeforeUnmount } from 'vue'
import { X_TAB_BOX_KEY, type XTabEntry, type XTabValue } from './XTabBox.vue'
import { useXId } from './shared'

const props = withDefaults(
  defineProps<{
    value: XTabValue
    /** 탭 라벨. #label 슬롯으로 바꿀 수 있습니다. */
    label?: string
    disabled?: boolean
  }>(),
  { label: undefined, disabled: false },
)

const slots = defineSlots<{ default?: () => unknown; label?: () => unknown }>()

const box = inject(X_TAB_BOX_KEY, null)
const tabId = useXId('x-tab')
const panelId = useXId('x-tab-panel')

// 부모가 라벨 줄을 그리므로 값·상태·라벨을 등록합니다.
const entry: XTabEntry = {
  get value() {
    return props.value
  },
  get disabled() {
    return props.disabled
  },
  tabId,
  panelId,
  renderLabel: () => (slots.label ? slots.label() : (props.label ?? String(props.value))) as never,
}

box?.register(entry)
onBeforeUnmount(() => box?.unregister(entry))

const active = computed(() => (box ? box.isActive(props.value) : true))
</script>

<template>
  <div
    v-if="active"
    :id="panelId"
    class="x-tab-panel"
    role="tabpanel"
    :aria-labelledby="tabId"
    tabindex="0"
  >
    <slot />
  </div>
</template>

<style>
.x-tab-panel {
  min-width: 0;
}
.x-tab-panel:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
  border-radius: var(--x-radius-sm);
}
</style>
