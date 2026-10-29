<script setup lang="ts">
// 제목 줄 스켈레톤: 제목, 설명 한 줄, 오른쪽 버튼과 위치(breadcrumb)
withDefaults(defineProps<{ breadcrumbs?: boolean; action?: boolean }>(), {
  breadcrumbs: true,
  action: false,
})
</script>

<template>
  <x-box contents-gap="xsmall">
    <x-box auto-layout="row" align="center" justify="between" contents-gap="medium" wrap>
      <x-skeleton width="224px" height="24px" />
      <x-box auto-layout="row" align="center" contents-gap="small">
        <x-skeleton v-if="action" width="96px" height="28px" />
        <x-skeleton v-if="breadcrumbs" width="160px" height="16px" />
      </x-box>
    </x-box>
    <x-skeleton width="288px" height="16px" />
  </x-box>
</template>
