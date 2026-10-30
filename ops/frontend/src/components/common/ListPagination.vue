<script setup lang="ts">
// 목록 아래의 「이전 / 쪽수 / 다음」 버튼. 쪽이 하나뿐이고 첫 쪽이면 그리지 않는다.
// 쪽 이동(라우트 쿼리 변경)은 화면이 change를 받아서 한다.
// 불러오는 동안 잠그기와 목록이 줄어 지금 쪽이 마지막 쪽보다 뒤인 경우를 다뤄야 해서 x-pagination 대신 버튼 두 개로 둔다.
defineProps<{
  page: number
  pageCount: number
  /** 불러오거나 저장하는 동안 버튼을 잠근다. */
  disabled?: boolean
}>()

const emit = defineEmits<{
  change: [page: number]
}>()
</script>

<template>
  <x-box
    v-if="pageCount > 1 || page > 1"
    auto-layout="row"
    align="center"
    justify="center"
    contents-gap="small"
  >
    <x-button
      size="small"
      icon="chevron-left"
      text="이전"
      :disabled="page <= 1 || disabled"
      @click="emit('change', page - 1)"
    />
    <span class="hp-num">{{ page }} / {{ pageCount }}</span>
    <x-button
      size="small"
      trailing-icon="chevron-right"
      text="다음"
      :disabled="page >= pageCount || disabled"
      @click="emit('change', page + 1)"
    />
  </x-box>
</template>
