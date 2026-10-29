<script setup lang="ts">
withDefaults(
  defineProps<{
    /** medium: 위쪽 padding 12px(카드 하단 버튼), small: 8px */
    size?: 'small' | 'medium'
  }>(),
  { size: 'medium' },
)
</script>

<template>
  <div class="x-footer" :class="`x-footer--${size}`">
    <div v-if="$slots.top" class="x-footer__top"><slot name="top" /></div>
    <div v-if="$slots.left || $slots.default" class="x-footer__row">
      <div class="x-footer__left"><slot name="left" /></div>
      <div class="x-footer__right"><slot /></div>
    </div>
    <div v-if="$slots.bottom" class="x-footer__bottom"><slot name="bottom" /></div>
  </div>
</template>

<style>
.x-footer {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.x-footer--medium {
  padding-top: var(--x-spacing-md);
}
.x-footer--small {
  padding-top: var(--x-spacing-sm);
}
.x-footer__row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.x-footer__left,
.x-footer__right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.x-footer__right {
  margin-left: auto;
  justify-content: flex-end;
}
</style>
