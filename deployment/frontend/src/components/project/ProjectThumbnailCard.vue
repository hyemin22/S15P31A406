<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { CameraIcon, ImageUpIcon, Trash2Icon } from '@lucide/vue'
import {
  captureThumbnail,
  deleteThumbnail,
  getProject,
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
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import AppThumbnail from '@/components/project/AppThumbnail.vue'

/**
 * 앱 상세의 「화면 미리보기」(PROJ-12~15). 담당 현업자와 관리자는 이미지를 올리거나 지우고, 확인용 주소의 첫 화면을 바로 찍게 합니다.
 * 촬영은 1~2분 걸리므로 요청한 뒤 [CAPTURE_CHECKS]번만 상세(PROJ-02)를 다시 읽어 바뀐 이미지를 보여 주고, 그래도 그대로면 「다시 확인」을 둡니다.
 */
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

/** 촬영을 요청한 뒤 상세를 다시 읽는 횟수와 간격. 끝없이 다시 읽지 않습니다. */
const CAPTURE_CHECKS = 6
const CAPTURE_CHECK_INTERVAL_MS = 20_000

/** requesting: 요청 중, waiting: 결과를 기다리며 다시 읽는 중, stale: 다시 읽기를 마쳤지만 아직 그대로 */
const capture = ref<'idle' | 'requesting' | 'waiting' | 'stale'>('idle')
const capturing = computed(() => capture.value === 'requesting' || capture.value === 'waiting')
let captureFrom: string | null = null
let checksLeft = 0
let checkTimer: ReturnType<typeof setTimeout> | undefined

const captureBlockedReason = computed(() => {
  if (!props.project.thumbnailCaptureEnabled) return '화면 자동 촬영이 준비되지 않았습니다.'
  if (!props.project.developImageName) return '확인용 배포 뒤에 찍을 수 있습니다.'
  return ''
})

async function requestCapture() {
  if (capturing.value || busy.value) return
  errorMessage.value = ''
  capture.value = 'requesting'
  try {
    await captureThumbnail(props.project.projectId)
  } catch (error) {
    capture.value = 'idle'
    errorMessage.value =
      error instanceof ApiError ? error.message : '촬영을 요청하지 못했습니다. 다시 시도해 주세요.'
    return
  }
  captureFrom = props.project.thumbnailUrl
  waitForCapture(CAPTURE_CHECKS, CAPTURE_CHECK_INTERVAL_MS)
}

function waitForCapture(checks: number, delay: number) {
  checksLeft = checks
  capture.value = 'waiting'
  clearTimeout(checkTimer)
  checkTimer = setTimeout(checkCaptured, delay)
}

async function checkCaptured() {
  checksLeft -= 1
  try {
    const latest = await getProject(props.project.projectId)
    if (capture.value !== 'waiting') return
    if (latest.thumbnailUrl !== captureFrom) {
      capture.value = 'idle'
      emit('changed', latest.thumbnailUrl)
      return
    }
  } catch {
    // 다음 확인에서 다시 읽습니다.
  }
  if (capture.value !== 'waiting') return
  if (checksLeft > 0) checkTimer = setTimeout(checkCaptured, CAPTURE_CHECK_INTERVAL_MS)
  else capture.value = 'stale'
}

/** 직접 올리거나 지웠으면 그 이미지가 보이므로 촬영 결과를 더 기다리지 않습니다. */
function stopWaiting() {
  clearTimeout(checkTimer)
  capture.value = 'idle'
}

onBeforeUnmount(() => clearTimeout(checkTimer))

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
    stopWaiting()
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
    stopWaiting()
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
        확인용 배포 뒤 첫 화면을 자동으로 찍어 쓰고, 직접 올린 이미지는 배포 뒤 자동 촬영으로 바뀌지
        않습니다. 「자동으로 찍기」를 누르면 지금 확인용 주소의 첫 화면으로 바꿉니다.
      </p>
      <p v-if="errorMessage" role="alert" class="text-caption text-danger">{{ errorMessage }}</p>
      <p
        v-if="capture === 'waiting' || capture === 'stale'"
        role="status"
        class="text-caption text-muted-foreground"
      >
        <template v-if="capture === 'waiting'">
          촬영을 요청했습니다. 1~2분 뒤 이미지가 바뀝니다.
        </template>
        <template v-else>
          아직 이미지가 바뀌지 않았습니다. 잠시 뒤 다시 확인해 주세요.
          <Button variant="link" size="sm" class="h-auto px-0" @click="waitForCapture(1, 0)">
            다시 확인
          </Button>
        </template>
      </p>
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
        <DisabledReasonButton v-if="captureBlockedReason" :reason="captureBlockedReason">
          <CameraIcon aria-hidden="true" />자동으로 찍기
        </DisabledReasonButton>
        <Button
          v-else
          variant="outline"
          :disabled="busy || capturing"
          data-testid="thumbnail-capture"
          @click="requestCapture"
        >
          <CameraIcon aria-hidden="true" />
          {{ capturing ? '촬영하고 있습니다' : '자동으로 찍기' }}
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
