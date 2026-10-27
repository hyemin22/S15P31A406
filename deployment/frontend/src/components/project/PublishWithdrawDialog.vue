<script setup lang="ts">
import { ref, watch } from 'vue'
import { cancelPublishRequest } from '@/api/publishRequest'
import { ApiError } from '@/api/http'
import { Button } from '@/components/ui/button'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'

const props = defineProps<{
  /** 회수할 승인 대기 요청. 그 사이 판정되어 앱을 다시 불러왔으면 null입니다. */
  publishRequestId: number | null
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  /** 요청 상태가 바뀌었으니 앱을 다시 불러옵니다. 회수했거나 승인자가 먼저 판정한 경우입니다. */
  changed: []
}>()

// 승인자가 먼저 판정해서 회수할 수 없을 때 받는 오류 코드(409)
const NOT_CANCELABLE = 'ERR-DEP-05'

const submitting = ref(false)
const errorMessage = ref('')

watch(open, (isOpen) => {
  if (isOpen) errorMessage.value = ''
})

/** DEP-05로 요청을 취소합니다. 실패하면 창을 닫지 않고 이유를 보여 줍니다. */
async function withdraw() {
  if (props.publishRequestId === null || submitting.value) return
  errorMessage.value = ''
  submitting.value = true
  try {
    await cancelPublishRequest(props.publishRequestId)
    open.value = false
    emit('changed')
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '심사를 회수하지 못했습니다. 다시 시도해 주세요.'
    if (error instanceof ApiError && error.code === NOT_CANCELABLE) emit('changed')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AlertDialog v-model:open="open">
    <AlertDialogContent class="text-body">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-card-title font-bold"
          >공개 심사를 회수할까요?</AlertDialogTitle
        >
        <AlertDialogDescription class="text-caption">
          승인 대기 중인 공개 요청을 취소합니다. 회수하면 다시 확인용 배포를 하고 새로 공개 요청을
          보낼 수 있습니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <p v-if="errorMessage" role="alert" class="text-caption text-danger">{{ errorMessage }}</p>
      <AlertDialogFooter>
        <AlertDialogCancel>돌아가기</AlertDialogCancel>
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
        <Button
          variant="warning"
          :disabled="publishRequestId === null || submitting"
          @click="withdraw"
        >
          {{ submitting ? '회수하고 있습니다' : '심사 회수' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
