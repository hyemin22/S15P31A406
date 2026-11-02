<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    /** info: 알림(연한 파랑), warning: 할 일이 있는 상태(연한 노랑), error: 거절·실패(연한 빨강) */
    tone?: 'info' | 'warning' | 'error'
    /** 굵게 보여 줄 첫 줄. 없으면 본문만 보여 줍니다. */
    title?: string
  }>(),
  { tone: 'info', title: undefined },
)

/**
 * 아이콘과 연한 배경으로 상태·안내·거절 이유를 보여 주는 상자입니다. 빨간 글자만 늘어놓지 않고,
 * 운영 관리 서비스 상세의 작업 결과 안내(notice-box)와 같은 모양으로 맞춥니다.
 * 거절·실패(error)는 화면 낭독기가 바로 읽도록 alert, 나머지는 status로 알립니다.
 */
const icon = computed(() =>
  props.tone === 'error'
    ? 'alert-circle'
    : props.tone === 'warning'
      ? 'alert-triangle'
      : 'info-circle',
)
</script>

<template>
  <div
    class="notice-box"
    :class="`notice-box--${tone}`"
    :role="tone === 'error' ? 'alert' : 'status'"
  >
    <x-icon :icon="icon" size="sm" class="notice-box__icon" />
    <div class="notice-box__body">
      <p v-if="title" class="notice-box__title">{{ title }}</p>
      <slot />
    </div>
  </div>
</template>

<style scoped>
.notice-box {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  line-height: 1.6;
}
.notice-box--info {
  background: var(--x-color-badge-info-bg);
  color: var(--x-color-badge-info-fg);
}
.notice-box--warning {
  background: var(--x-color-badge-warning-bg);
  color: var(--x-color-badge-warning-fg);
}
.notice-box--error {
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.notice-box__icon {
  flex-shrink: 0;
  margin-top: var(--x-spacing-2xs);
}
.notice-box__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.notice-box__title {
  margin: 0;
  font-weight: 600;
}
.notice-box__body :deep(p),
.notice-box__body :deep(ol),
.notice-box__body :deep(ul) {
  margin: 0;
}
.notice-box__body :deep(ol),
.notice-box__body :deep(ul) {
  padding-left: var(--x-spacing-xl);
}
.notice-box__body :deep(ol) {
  list-style: decimal;
}
.notice-box__body :deep(ul) {
  list-style: disc;
}
</style>
