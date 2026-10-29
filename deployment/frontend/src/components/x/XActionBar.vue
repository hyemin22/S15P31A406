<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    /** 왼쪽 "총 N" */
    total?: number
    /** 있으면 "선택 N"을 함께 보입니다. */
    selectedCount?: number
    /** 건수 옆 보조 설명 */
    description?: string
  }>(),
  { total: undefined, selectedCount: undefined, description: undefined },
)

function format(value: number): string {
  return value.toLocaleString('ko-KR')
}

const totalText = computed(() => (props.total == null ? null : format(props.total)))
const selectedText = computed(() =>
  props.selectedCount == null ? null : format(props.selectedCount),
)
</script>

<template>
  <div class="x-action-bar">
    <div class="x-action-bar__left">
      <span v-if="totalText != null" class="x-action-bar__count">
        총 <strong class="x-action-bar__number">{{ totalText }}</strong>
      </span>
      <span v-if="selectedText != null || $slots.selected" class="x-action-bar__count">
        <template v-if="selectedText != null">
          선택 <strong class="x-action-bar__number">{{ selectedText }}</strong>
        </template>
        <slot name="selected" />
      </span>
      <span v-if="description" class="x-action-bar__description">{{ description }}</span>
      <slot name="left" />
      <div v-if="$slots['left-button-group']" class="x-action-bar__buttons">
        <slot name="left-button-group" />
      </div>
    </div>
    <div v-if="$slots.default" class="x-action-bar__buttons x-action-bar__right">
      <slot />
    </div>
  </div>
</template>

<style>
.x-action-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm-md);
}
.x-action-bar__left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-md);
  min-width: 0;
}
.x-action-bar__count {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-base);
  font-size: 13px;
  font-weight: 500;
  line-height: 20px;
  white-space: nowrap;
}
.x-action-bar__number {
  color: var(--x-color-fg-primary);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.x-action-bar__description {
  color: var(--x-color-fg-tertiary);
  font-size: 13px;
  line-height: 20px;
}
.x-action-bar__buttons {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.x-action-bar__right {
  margin-left: auto;
  justify-content: flex-end;
}
</style>
