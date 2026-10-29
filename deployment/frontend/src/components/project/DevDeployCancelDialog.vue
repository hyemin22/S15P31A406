<script setup lang="ts">
import { ref, watch } from 'vue'
import { cancelDevDeploy } from '@/api/deployment'
import { ApiError } from '@/api/http'

const props = defineProps<{
  /** 취소할 확인용 배포 */
  deploymentId: string
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  /** 배포 상태가 바뀌었으니 앱을 다시 불러옵니다. 취소했거나 그 사이 빌드가 끝나 반영 중인 경우입니다. */
  changed: []
}>()

// 그 사이 빌드가 끝나 확인용 주소에 반영 중이라 취소할 수 없을 때 받는 오류 코드(409)
const NOT_CANCELABLE = 'ERR-DEP-12'

const submitting = ref(false)
const errorMessage = ref('')

watch(open, (isOpen) => {
  if (isOpen) errorMessage.value = ''
})

/** DEP-16으로 빌드를 멈춥니다. 이미 끝난 빌드면 서버가 실제 결과로 바로잡습니다. 실패하면 창을 닫지 않고 이유를 보여 줍니다. */
async function cancel() {
  if (submitting.value) return
  errorMessage.value = ''
  submitting.value = true
  try {
    await cancelDevDeploy(props.deploymentId)
    open.value = false
    emit('changed')
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError
        ? error.message
        : '확인용 배포를 취소하지 못했습니다. 다시 시도해 주세요.'
    if (error instanceof ApiError && error.code === NOT_CANCELABLE) emit('changed')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <x-modal v-model:open="open" alert size="small" title="확인용 배포를 취소할까요?">
    <p class="x-fc--secondary">
      진행 중인 빌드를 멈춥니다. 확인용 주소는 지금 떠 있는 버전 그대로이고, 언제든 다시 배포할 수
      있습니다.
    </p>
    <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">{{ errorMessage }}</p>
    <template #action>
      <x-button text="돌아가기" @click="open = false" />
      <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 확인 함수 대신 창 안의 버튼을 씁니다. -->
      <x-button
        shape="solid"
        color="error"
        :disabled="submitting"
        :text="submitting ? '취소하고 있습니다' : '배포 취소'"
        @click="cancel"
      />
    </template>
  </x-modal>
</template>
