<script setup lang="ts">
// 페이지 본문의 흰 카드(x-page-contents). 제목이나 버튼이 있으면 위에 제목 줄(x-box 제목 18px)을 둡니다.
defineProps<{
  title?: string
}>()
</script>

<template>
  <x-page-contents gap="large">
    <x-box v-if="title || $slots.actions" :title="title" class="section-card__header">
      <template v-if="$slots.actions" #action>
        <slot name="actions" />
      </template>
    </x-box>
    <slot />
  </x-page-contents>
</template>

<style scoped>
/* 제목 줄만 쓰는 x-box이므로 빈 본문 자리를 없앱니다. */
.section-card__header :deep(.x-box__contents:empty) {
  display: none;
}
.section-card__header :deep(.x-box__action) {
  flex-wrap: wrap;
}
</style>
