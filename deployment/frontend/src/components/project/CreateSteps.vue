<script setup lang="ts">
// 새 앱 만들기(PRJ-02)와 저장소 생성(PRJ-02b)의 진행 단계
const STEPS = ['기본 정보', '저장소 생성', '개발 시작']

defineProps<{
  /** 지금 단계(0부터) */
  current: number
}>()

function stateOf(index: number, current: number): 'done' | 'current' | 'todo' {
  if (index < current) return 'done'
  return index === current ? 'current' : 'todo'
}
</script>

<template>
  <ol class="create-steps" aria-label="진행 단계">
    <li
      v-for="(step, index) in STEPS"
      :key="step"
      :aria-current="index === current ? 'step' : undefined"
      class="create-steps__item"
      :class="`create-steps__item--${stateOf(index, current)}`"
    >
      <span class="create-steps__mark hp-fs--sm" aria-hidden="true">
        <x-icon v-if="index < current" icon="check" size="xs" />
        <template v-else>{{ index + 1 }}</template>
      </span>
      <span :class="{ 'hp-fw--bold': index === current }">{{ step }}</span>
      <span v-if="index < STEPS.length - 1" class="create-steps__line" aria-hidden="true" />
    </li>
  </ol>
</template>

<style scoped>
.create-steps {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.create-steps__item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-tertiary);
}
.create-steps__mark {
  display: grid;
  place-items: center;
  width: var(--x-size-base-sm);
  height: var(--x-size-base-sm);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-base);
}
.create-steps__item--done .create-steps__mark {
  border-color: var(--x-color-border-success);
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-fg-success);
}
.create-steps__item--current {
  color: var(--x-color-fg-base);
}
.create-steps__item--current .create-steps__mark {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-primary-invert);
}
.create-steps__line {
  width: var(--x-size-base-sm);
  height: var(--x-border-width-md);
  margin: 0 var(--x-spacing-xs);
  background: var(--x-color-border-divider);
}
</style>
