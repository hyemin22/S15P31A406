<script setup lang="ts">
import XIcon from './XIcon.vue'

const props = withDefaults(
  defineProps<{
    text?: string
    /** 칩 전체를 누를 수 있게 합니다(@click). */
    clickable?: boolean
    /** 오른쪽 삭제 버튼(@delete) */
    removeButton?: boolean
    leadingIcon?: string
    /** 이 저장소 추가: 필터 칩 선택 상태. 주면 aria-pressed로 알립니다. */
    selected?: boolean
  }>(),
  {
    text: undefined,
    clickable: false,
    removeButton: false,
    leadingIcon: undefined,
    selected: undefined,
  },
)

const emit = defineEmits<{ click: [event: MouseEvent]; delete: [event: MouseEvent] }>()

function onClick(event: MouseEvent) {
  if (props.clickable) emit('click', event)
}
</script>

<template>
  <span
    class="x-chip"
    :class="{
      'x-chip--clickable': clickable,
      'x-chip--selected': selected,
      'x-chip--removable': removeButton,
    }"
  >
    <component
      :is="clickable ? 'button' : 'span'"
      class="x-chip__main"
      :type="clickable ? 'button' : undefined"
      :aria-pressed="clickable && selected !== undefined ? selected : undefined"
      @click="onClick"
    >
      <XIcon v-if="leadingIcon" :icon="leadingIcon" size="sm" />
      <span class="x-chip__text"
        ><slot>{{ text }}</slot></span
      >
    </component>
    <button
      v-if="removeButton"
      type="button"
      class="x-chip__remove"
      aria-label="삭제"
      @click.stop="emit('delete', $event)"
    >
      <XIcon icon="x-close" size="xs" />
    </button>
  </span>
</template>

<style>
.x-chip {
  display: inline-flex;
  flex: none;
  align-items: center;
  max-width: 100%;
  height: var(--x-size-base-sm-md);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-fill);
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  white-space: nowrap;
  transition:
    background-color 0.15s,
    color 0.15s;
}
.x-chip__main {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  min-width: 0;
  height: 100%;
  padding: 0 var(--x-spacing-md);
  border: 0;
  border-radius: inherit;
  background: none;
  color: inherit;
  font: inherit;
}
.x-chip--removable .x-chip__main {
  padding-right: var(--x-spacing-2xs);
}
.x-chip__text {
  overflow: hidden;
  text-overflow: ellipsis;
}
.x-chip--clickable .x-chip__main {
  cursor: pointer;
}
.x-chip--clickable:hover {
  background: var(--x-color-bg-neutral);
}
.x-chip__main:focus-visible,
.x-chip__remove:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-chip--selected,
.x-chip--selected:hover {
  background: var(--x-color-bg-primary-tint);
  color: var(--x-color-fg-primary-bold);
  font-weight: 600;
}
.x-chip__remove {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--x-size-base-xs-sm);
  height: var(--x-size-base-xs-sm);
  margin-right: var(--x-spacing-xs);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-full);
  background: none;
  color: var(--x-color-fg-neutral);
  cursor: pointer;
}
.x-chip__remove:hover {
  background: var(--x-color-bg-neutral);
  color: var(--x-color-fg-neutral-bold);
}
</style>
