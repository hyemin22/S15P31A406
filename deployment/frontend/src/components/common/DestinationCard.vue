<script setup lang="ts">
import { RouterLink } from 'vue-router'

// 내 정보 화면의 이동 카드. 이 앱 안의 화면은 to, 다른 앱은 href(같은 탭)로 엽니다.
// 링크라서 x-card(role=button) 대신 같은 모양의 링크로 그립니다. icon은 x-icon 이름입니다.
defineProps<{
  title: string
  description: string
  icon: string
  to?: string
  href?: string
}>()
</script>

<template>
  <component :is="to ? RouterLink : 'a'" v-bind="to ? { to } : { href }" class="destination-card">
    <x-icon :icon="icon" size="sm-md" class="destination-card__icon" />
    <span class="destination-card__body">
      <span class="destination-card__title">{{ title }}</span>
      <span class="destination-card__description">{{ description }}</span>
    </span>
    <x-icon icon="arrow-right" class="destination-card__arrow" />
  </component>
</template>

<style scoped>
/* x-card clickable과 같은 모양: 흰 배경, 1.5px 테두리, radius 8px, hover 시 primary 테두리 */
.destination-card {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-lg);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  text-align: left;
  transition:
    border-color 0.15s,
    background-color 0.15s;
}
.destination-card:hover {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary-tint);
}
.destination-card:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.destination-card__icon {
  color: var(--x-color-fg-primary);
}
.destination-card__body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.destination-card__title {
  font-weight: 600;
}
.destination-card__description {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.destination-card__arrow {
  color: var(--x-color-fg-neutral);
}
.destination-card:hover .destination-card__arrow {
  color: var(--x-color-fg-primary);
}
</style>
