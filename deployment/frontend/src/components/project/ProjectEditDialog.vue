<script setup lang="ts">
import { ref, watch } from 'vue'
import type { ProjectDetail } from '@/api/project'
import { updateProject } from '@/api/project'
import { ApiError } from '@/api/http'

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
  <x-modal v-model:open="open" title="앱 정보 수정">
    <p class="x-fc--tertiary hp-fs--sm">이름과 설명은 앱 스토어와 앱 만들기에 바로 반영됩니다.</p>

    <form id="project-edit-form" class="edit-form" @submit.prevent="submit">
      <div class="edit-form__field">
        <x-input-label for="edit-name">앱 이름</x-input-label>
        <x-text-field
          id="edit-name"
          v-model="name"
          :maxlength="NAME_MAX_LENGTH"
          :aria-invalid="nameInvalid ? 'true' : undefined"
        />
      </div>

      <!-- 설명은 라벨 옆이 아니라 값 아래 줄에 둡니다(공개 요청 화면과 같은 규칙). -->
      <div class="edit-form__field">
        <span class="hp-fw--medium x-fc--secondary">서비스 주소</span>
        <p class="hp-break">{{ project.serviceUrl }}</p>
        <p class="x-helper-text">바꿀 수 없습니다</p>
      </div>

      <div class="edit-form__field">
        <x-input-label for="edit-description">
          설명<span class="label-optional x-fc--hint hp-fs--sm">선택</span>
        </x-input-label>
        <x-text-area
          id="edit-description"
          v-model="description"
          :rows="5"
          :maxlength="DESCRIPTION_MAX_LENGTH"
          counter
        />
      </div>

      <p v-if="errorMessage" role="alert" class="x-fc--error hp-fs--sm">
        {{ errorMessage }}
      </p>
    </form>

    <template #action>
      <x-button text="취소" @click="open = false" />
      <x-button
        type="submit"
        form="project-edit-form"
        shape="solid"
        color="primary"
        text="저장"
        :disabled="submitting"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.label-optional {
  margin-left: var(--x-spacing-xs);
}
.edit-form {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg-xl);
}
.edit-form__field {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
</style>
