<script setup lang="ts">
withDefaults(
  defineProps<{
    /** 이어 줄 입력의 id */
    for?: string
    /** 라벨 앞 빨간 * */
    required?: boolean
  }>(),
  { for: undefined, required: false },
)
</script>

<template>
  <label class="x-input-label" :for="$props.for">
    <span v-if="required" class="x-input-label__required" aria-hidden="true">*</span>
    <slot />
    <span v-if="required" class="sr-only">(필수)</span>
  </label>
</template>

<style>
/* 폼 밖에서 입력 앞에 붙이는 라벨: 13px/500, secondary */
.x-input-label {
  display: inline-flex;
  flex: none;
  align-items: center;
  min-height: var(--x-size-base-sm-md);
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 500;
  line-height: 18px;
}
.x-input-label__required {
  margin-right: var(--x-spacing-2xs);
  color: var(--x-color-fg-error);
}
</style>
