<script lang="ts">
import type { RouteLocationRaw } from 'vue-router'

export interface Breadcrumb {
  label: string
  to: RouteLocationRaw
}
</script>

<script setup lang="ts">
import { computed, useSlots } from 'vue'
import { RouterLink } from 'vue-router'

// 페이지 제목 줄: x-header(h3 크기) 왼쪽에 제목, 오른쪽 끝에 버튼과 위치(breadcrumb)를 둡니다.
// 제목 태그는 구역 제목(h3)보다 한 단계 위인 h2로 둡니다. 설명은 제목 아래 보조 글자로 둡니다.
// 버튼과 위치가 둘 다 있으면 위치를 오른쪽 위에 두고, 버튼은 그 아래 줄(설명 오른쪽)에 오른쪽 정렬로 둡니다(S15P31A406-497).
const props = defineProps<{
  title: string
  breadcrumbs?: Breadcrumb[]
}>()

const slots = useSlots()
const stacked = computed(() => Boolean(slots.actions && props.breadcrumbs?.length))
</script>

<template>
  <div class="page-header">
    <x-header size="h3" as="h2">
      {{ title }}
      <template v-if="$slots.actions && !stacked" #action>
        <slot name="actions" />
      </template>
      <template v-if="breadcrumbs?.length" #breadcrumb>
        <template v-for="crumb in breadcrumbs" :key="crumb.label">
          <RouterLink :to="crumb.to" class="page-header__crumb">{{ crumb.label }}</RouterLink>
          <x-icon icon="chevron-right" size="xs" />
        </template>
        <span class="page-header__current">{{ title }}</span>
      </template>
    </x-header>
    <div v-if="stacked" class="page-header__sub">
      <div v-if="$slots.description" class="page-header__description">
        <slot name="description" />
      </div>
      <div class="page-header__actions">
        <slot name="actions" />
      </div>
    </div>
    <div v-else-if="$slots.description" class="page-header__description">
      <slot name="description" />
    </div>
  </div>
</template>

<style scoped>
.page-header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  min-width: 0;
}
.page-header__crumb:hover {
  text-decoration: underline;
}
.page-header__current {
  color: var(--x-color-fg-base);
}
.page-header__description {
  min-width: 0;
  color: var(--x-color-fg-tertiary);
}
/* 설명과 버튼이 한 줄에 들어가지 않으면 버튼이 다음 줄 오른쪽 끝으로 내려갑니다. */
.page-header__sub {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
  min-width: 0;
}
.page-header__actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  min-width: 0;
  margin-left: auto;
}
</style>
