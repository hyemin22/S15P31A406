<script setup lang="ts">
import { ref } from 'vue'
import { ImageUpIcon, Trash2Icon } from '@lucide/vue'
import {
  deleteThumbnail,
  THUMBNAIL_MAX_BYTES,
  THUMBNAIL_TYPES,
  uploadThumbnail,
  type ProjectDetail,
} from '@/api/project'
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
import SectionCard from '@/components/common/SectionCard.vue'
import AppThumbnail from '@/components/project/AppThumbnail.vue'

/** 앱 상세의 「화면 미리보기」(PROJ-12~14). 담당 현업자와 관리자는 이미지를 올리거나 지웁니다. */
const props = defineProps<{
  project: ProjectDetail
  /** 담당 현업자 · 관리자. 실제 권한은 API가 다시 확인합니다. */
  canEdit: boolean
}>()

const emit = defineEmits<{
  /** 썸네일이 바뀌었습니다. 지웠으면 null입니다. */
  changed: [thumbnailUrl: string | null]
}>()

const input = ref<HTMLInputElement>()
const busy = ref(false)
const errorMessage = ref('')
const deleteOpen = ref(false)

async function onFileChange() {
  const file = input.value?.files?.[0]
  if (input.value) input.value.value = ''
  if (!file) return
  errorMessage.value = ''
  // 서버와 같은 기준으로 먼저 걸러 큰 파일을 보내지 않습니다. 형식은 서버가 파일 앞부분으로 다시 확인합니다.
  if (!THUMBNAIL_TYPES.includes(file.type)) {
    errorMessage.value = 'PNG, JPG, WebP 이미지만 올릴 수 있습니다.'
    return
  }
  if (file.size > THUMBNAIL_MAX_BYTES) {
    errorMessage.value = '2MB 이하인 이미지만 올릴 수 있습니다.'
    return
  }
  busy.value = true
  try {
    emit('changed', await uploadThumbnail(props.project.projectId, file))
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '이미지를 올리지 못했습니다. 다시 시도해 주세요.'
  } finally {
    busy.value = false
  }
}

async function remove() {
  if (busy.value) return
  errorMessage.value = ''
  busy.value = true
  try {
    await deleteThumbnail(props.project.projectId)
    deleteOpen.value = false
    emit('changed', null)
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '이미지를 지우지 못했습니다. 다시 시도해 주세요.'
    deleteOpen.value = false
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <SectionCard title="화면 미리보기">
    <AppThumbnail :url="project.thumbnailUrl" :name="project.name" />
    <template v-if="canEdit">
      <p class="text-caption text-muted-foreground">
        PNG, JPG, WebP 이미지(2MB 이하)를 올리면 앱 스토어 카드와 앱 상세에 보입니다. 올리지 않으면
        확인용 배포 뒤 첫 화면을 자동으로 찍어 쓰고, 직접 올린 이미지는 자동 촬영으로 바뀌지
        않습니다.
      </p>
      <p v-if="errorMessage" role="alert" class="text-caption text-danger">{{ errorMessage }}</p>
      <div class="flex flex-wrap justify-end gap-2 border-t pt-4">
        <input
          ref="input"
          type="file"
          accept="image/png,image/jpeg,image/webp"
          class="sr-only"
          tabindex="-1"
          aria-label="화면 미리보기 이미지 파일"
          data-testid="thumbnail-input"
          @change="onFileChange"
        />
        <Button
          v-if="project.thumbnailUrl"
          variant="outline"
          :disabled="busy"
          @click="deleteOpen = true"
        >
          <Trash2Icon aria-hidden="true" />지우기
        </Button>
        <Button :disabled="busy" @click="input?.click()">
          <ImageUpIcon aria-hidden="true" />
          {{
            busy ? '처리하고 있습니다' : project.thumbnailUrl ? '이미지 바꾸기' : '이미지 올리기'
          }}
        </Button>
      </div>
    </template>
  </SectionCard>

  <AlertDialog v-if="canEdit" v-model:open="deleteOpen">
    <AlertDialogContent class="text-body">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-card-title font-bold">이미지를 지울까요?</AlertDialogTitle>
        <AlertDialogDescription class="text-caption">
          지우면 앱 스토어 카드와 앱 상세에 기본 그림이 보입니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel>돌아가기</AlertDialogCancel>
        <Button variant="destructive" :disabled="busy" @click="remove">지우기</Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
