<script setup lang="ts">
// 목록 아래의 쪽 이동(GSC X x-pagination, 번호 버튼). 쪽 이동(라우트 쿼리 변경)은 화면이 change를 받아서 한다.
// x-pagination에 없는 두 가지를 여기서 다룬다.
// - 불러오거나 저장하는 동안에는 누를 수 없게 잠근다(inert).
// - 목록이 줄어 지금 쪽이 마지막 쪽보다 뒤여도 지금 쪽까지 번호를 두어 앞쪽으로 돌아갈 수 있게 한다.
import { computed } from 'vue'
import type { XPaginationState } from '@/components/x/XPagination.vue'

const props = defineProps<{
  page: number
  pageCount: number
  /** 불러오거나 저장하는 동안 버튼을 잠근다. */
  disabled?: boolean
}>()

const emit = defineEmits<{
  change: [page: number]
}>()

// x-pagination은 쪽수와 지금 쪽만 쓴다. 건수와 쪽당 개수는 쪽당 개수 선택을 둘 때만 쓰므로 비워 둔다.
const pagination = computed<XPaginationState>(() => ({
  totalCount: 0,
  totalPages: Math.max(props.pageCount, props.page),
  pageIndex: props.page,
  pageSize: 0,
}))

function move(page: number) {
  if (!props.disabled) emit('change', page)
}
</script>

<template>
  <x-pagination :pagination="pagination" :inert="disabled" @move="move" />
</template>
