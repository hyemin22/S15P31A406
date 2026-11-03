<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ProjectDetail } from '@/api/project'
import { stopProject } from '@/api/project'
import { ApiError } from '@/api/http'

const props = defineProps<{
  project: ProjectDetail
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  /** 중지를 시작했거나 그 사이 앱 상태가 바뀌었으니 앱을 다시 불러옵니다. */
  changed: []
}>()

/** 운영 관리 기록과 같은 한도(PROJ-16 · OPS-06) */
const REASON_MAX = 500
// 그 사이 다른 작업이 시작됐거나 이미 운영 중이 아니라 중지할 수 없을 때 받는 오류 코드(409)
const STALE_CODES = ['ERR-PROJ-14', 'ERR-SVC-01']

const reason = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const canSubmit = computed(() => reason.value.trim() !== '' && !submitting.value)

watch(open, (isOpen) => {
  if (!isOpen) return
  reason.value = ''
  errorMessage.value = ''
})

/** PROJ-16으로 운영 중지를 시작합니다. 실패하면 창을 닫지 않고 이유를 보여 줍니다. */
async function confirmStop() {
  if (!canSubmit.value) return
  errorMessage.value = ''
  submitting.value = true
  try {
    await stopProject(props.project.projectId, reason.value.trim())
    open.value = false
    emit('changed')
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '운영을 중지하지 못했습니다. 다시 시도해 주세요.'
    if (error instanceof ApiError && STALE_CODES.includes(error.code)) emit('changed')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <x-modal v-model:open="open" alert size="small" :title="`${project.name}의 운영을 중지할까요?`">
    <p class="x-fc--secondary">
      서비스 주소가 닫히고 앱 스토어에서 빠집니다. 앱 DB는 백업한 뒤 지우고, 중지한 날부터 90일 뒤
      앱을 삭제합니다. 다시 운영하려면 확인용 배포를 한 뒤 공개 요청을 내고 승인을 받아야 합니다.
    </p>
    <form id="app-stop-form" class="stop-form" @submit.prevent="confirmStop">
      <x-input-label for="app-stop-reason">중지 사유</x-input-label>
      <x-text-area
        id="app-stop-reason"
        v-model="reason"
        :rows="3"
        :maxlength="REASON_MAX"
        counter
        placeholder="예: 업무가 끝나 더 쓰지 않습니다"
      />
    </form>
    <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">{{ errorMessage }}</p>
    <template #action>
      <x-button text="돌아가기" @click="open = false" />
      <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 확인 함수 대신 창 안의 버튼을 씁니다. -->
      <x-button
        type="submit"
        form="app-stop-form"
        shape="solid"
        color="error"
        :disabled="!canSubmit"
        :text="submitting ? '중지하고 있습니다' : '운영 중지'"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.stop-form {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
</style>
