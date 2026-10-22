<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ProjectDetail } from '@/api/project'
import { deleteProject } from '@/api/project'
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
import { Input } from '@/components/ui/input'

const props = defineProps<{
  project: ProjectDetail
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  deleted: []
}>()

// 되돌릴 수 없으므로 서비스 주소(도메인)를 직접 입력해야 지울 수 있습니다.
const confirmation = ref('')
const submitting = ref(false)
const errorMessage = ref('')

const confirmed = computed(() => confirmation.value.trim() === props.project.domain)

watch(open, (isOpen) => {
  if (!isOpen) return
  confirmation.value = ''
  errorMessage.value = ''
})

async function confirmDelete() {
  if (!confirmed.value || submitting.value) return
  errorMessage.value = ''
  submitting.value = true
  try {
    await deleteProject(props.project.projectId)
    open.value = false
    emit('deleted')
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '삭제하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AlertDialog v-model:open="open">
    <AlertDialogContent class="text-body">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-card-title font-bold">
          {{ project.name }}을(를) 삭제할까요?
        </AlertDialogTitle>
        <AlertDialogDescription class="text-caption">
          확인용 주소와 서비스 주소가 바로 닫히고, 실행 중인 앱과 올린 화면 파일, GitLab 저장소가
          지워집니다. 되돌릴 수 없습니다. 코드를 남기려면 삭제 대신 이관하세요.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <form id="project-delete-form" class="flex flex-col gap-2" @submit.prevent="confirmDelete">
        <label for="delete-confirmation" class="text-caption">
          확인을 위해 서비스 주소 <strong>{{ project.domain }}</strong
          >을(를) 입력해 주세요.
        </label>
        <Input
          id="delete-confirmation"
          v-model="confirmation"
          autocomplete="off"
          spellcheck="false"
          :placeholder="project.domain"
          class="h-10"
        />
      </form>
      <p v-if="errorMessage" role="alert" class="text-caption text-danger">{{ errorMessage }}</p>
      <AlertDialogFooter>
        <AlertDialogCancel>취소</AlertDialogCancel>
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
        <Button
          type="submit"
          form="project-delete-form"
          variant="destructive"
          :disabled="!confirmed || submitting"
        >
          {{ submitting ? '삭제하고 있습니다' : '삭제' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
