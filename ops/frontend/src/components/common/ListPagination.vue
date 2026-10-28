<script setup lang="ts">
import { Button } from '@/components/ui/button'

// 목록 아래의 「이전 / 쪽수 / 다음」 버튼. 쪽이 하나뿐이고 첫 쪽이면 그리지 않는다.
// 쪽 이동(라우트 쿼리 변경)은 화면이 change를 받아서 한다.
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
  <div v-if="pageCount > 1 || page > 1" class="flex items-center gap-2">
    <Button
      variant="secondary"
      size="sm"
      :disabled="page <= 1 || disabled"
      @click="emit('change', page - 1)"
    >
      이전
    </Button>
    <span class="tabular-nums">{{ page }} / {{ pageCount }}</span>
    <Button
      variant="secondary"
      size="sm"
      :disabled="page >= pageCount || disabled"
      @click="emit('change', page + 1)"
    >
      다음
    </Button>
  </div>
</template>
