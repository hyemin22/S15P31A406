<script setup lang="ts">
import { ref, watch } from 'vue'
import type { ProjectDetail } from '@/api/project'
import { updateProject } from '@/api/project'
import { ApiError } from '@/api/http'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'

const props = defineProps<{
  project: ProjectDetail
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  saved: [project: ProjectDetail]
}>()

// 서버(UpdateProjectRequest)와 같은 길이 제한
const NAME_MAX_LENGTH = 100
const DESCRIPTION_MAX_LENGTH = 2000

const name = ref('')
const description = ref('')
const nameInvalid = ref(false)
const submitting = ref(false)
const errorMessage = ref('')

// 열 때마다 지금 값으로 다시 채웁니다.
watch(open, (isOpen) => {
  if (!isOpen) return
  name.value = props.project.name
  description.value = props.project.description ?? ''
  nameInvalid.value = false
  errorMessage.value = ''
})

async function submit() {
  if (submitting.value) return
  errorMessage.value = ''
  nameInvalid.value = name.value.trim() === ''
  if (nameInvalid.value) {
    errorMessage.value = '앱 이름을 입력해 주세요.'
    return
  }
  submitting.value = true
  try {
    const saved = await updateProject(props.project.projectId, {
      name: name.value.trim(),
      description: description.value.trim() || null,
    })
    emit('saved', saved)
    open.value = false
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '저장하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="text-body sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">앱 정보 수정</DialogTitle>
        <DialogDescription class="text-caption">
          이름과 설명은 앱 스토어와 앱 만들기에 바로 반영됩니다.
        </DialogDescription>
      </DialogHeader>

      <form id="project-edit-form" class="flex flex-col gap-5" @submit.prevent="submit">
        <div class="flex flex-col gap-2">
          <label for="edit-name" class="font-bold">앱 이름</label>
          <Input
            id="edit-name"
            v-model="name"
            :maxlength="NAME_MAX_LENGTH"
            :aria-invalid="nameInvalid || undefined"
            class="h-10"
          />
        </div>

        <!-- 설명은 라벨 옆이 아니라 값 아래 줄에 둡니다(공개 요청 화면과 같은 규칙). -->
        <div class="flex flex-col gap-1">
          <span class="font-bold">서비스 주소</span>
          <p class="text-muted-foreground">{{ project.serviceUrl }}</p>
          <p class="text-caption text-muted-foreground">바꿀 수 없습니다</p>
        </div>

        <div class="flex flex-col gap-2">
          <label for="edit-description" class="font-bold">
            설명
            <span class="text-caption font-normal text-muted-foreground">선택</span>
          </label>
          <Textarea
            id="edit-description"
            v-model="description"
            :maxlength="DESCRIPTION_MAX_LENGTH"
            class="min-h-28 text-body"
          />
          <p class="self-end text-caption text-muted-foreground">
            {{ description.length }} / {{ DESCRIPTION_MAX_LENGTH }}
          </p>
        </div>

        <p v-if="errorMessage" role="alert" class="text-caption text-danger">
          {{ errorMessage }}
        </p>
      </form>

      <DialogFooter>
        <Button variant="outline" @click="open = false">취소</Button>
        <Button type="submit" form="project-edit-form" :disabled="submitting">저장</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
