<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ServiceDetail } from '@/api/service'
import { getServiceDetail } from '@/api/service'
import { ApiError, errorMessage } from '@/api/client'
import { stopService } from '@/api/lifecycle'
import { useLifecycleEvents } from '@/composables/useLifecycleEvents'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import { Textarea } from '@/components/ui/textarea'
import LifecycleTimeline from '@/components/common/LifecycleTimeline.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

const service = ref<ServiceDetail | null>(null)
const loadError = ref<string | null>(null)

// 앱을 바꾸는 사이 늦게 온 이전 앱의 응답이 화면을 덮지 않게 마지막 요청만 반영합니다.
let loadSeq = 0

/** 상세(OPS-10)를 불러옵니다. */
async function load() {
  const seq = ++loadSeq
  try {
    const detail = await getServiceDetail(props.projectId)
    if (seq !== loadSeq) return
    service.value = detail
    loadError.value = null
  } catch (error) {
    if (seq !== loadSeq) return
    service.value = null
    loadError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
  }
}

// 서비스 중지(OPS-06). 사유는 필수이고 500자까지입니다(기능 명세서 9.3.11).
// 버튼은 allowedActions에 STOP이 있을 때만 그립니다(api.md §4).
const REASON_MAX_LENGTH = 500
const stopOpen = ref(false)
const stopReason = ref('')
const stopReasonError = ref<string | null>(null)
const stopError = ref<string | null>(null)
const stopping = ref(false)
const notice = ref<{ text: string; failed: boolean } | null>(null)

const history = useLifecycleEvents(computed(() => props.projectId))

// 202는 "시작됨"이므로, 진행 중이던 작업이 끝나면 처리 이력의 마지막 기록으로 결과를 알립니다(api.md §4).
// 상태와 할 수 있는 동작이 바뀌었으므로 상세도 다시 불러옵니다.
watch(history.inProgress, (now, before) => {
  if (!before || now) return
  const latest = history.events.value[0]
  if (latest?.type === 'STOPPED') notice.value = { text: '중지를 마쳤습니다.', failed: false }
  if (latest?.type === 'STOP_FAILED') {
    notice.value = {
      text: '중지하지 못했습니다. 처리 이력에서 실패 단계를 확인하세요.',
      failed: true,
    }
  }
  load()
})

function openStopDialog(open: boolean) {
  // 요청 중에는 닫지 않습니다. 닫히면 실패를 볼 수 없고, 다시 열어 같은 요청을 보낼 수 있습니다.
  if (!open && stopping.value) return
  stopOpen.value = open
  if (open) {
    stopReason.value = ''
    stopReasonError.value = null
    stopError.value = null
  }
}

async function submitStop() {
  const reason = stopReason.value.trim()
  if (!reason) {
    stopReasonError.value = '중지 사유를 입력하세요.'
    return
  }
  if (reason.length > REASON_MAX_LENGTH) {
    stopReasonError.value = `중지 사유는 ${REASON_MAX_LENGTH}자까지 쓸 수 있습니다.`
    return
  }
  stopping.value = true
  stopReasonError.value = null
  stopError.value = null
  notice.value = null
  try {
    await stopService(props.projectId, reason)
    stopOpen.value = false
    notice.value = {
      text: '중지를 시작했습니다. 진행 상황은 처리 이력에서 확인하세요.',
      failed: false,
    }
    await Promise.all([history.reload(), load()])
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'reason') : undefined
    if (field) {
      stopReasonError.value = field.reason
    } else {
      stopError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
      // 409: 다른 작업이 먼저 시작됐거나 상태가 바뀌었으므로 다시 불러옵니다(api.md §3).
      if (error instanceof ApiError && error.status === 409) {
        await Promise.all([history.reload(), load()])
      }
    }
  } finally {
    stopping.value = false
  }
}

watch(
  () => props.projectId,
  () => {
    service.value = null
    loadError.value = null
    notice.value = null
    load()
  },
  { immediate: true },
)
</script>

<template>
  <template v-if="service">
    <PageHeader :title="service.name" :breadcrumbs="BREADCRUMBS">
      <template #actions>
        <div class="flex flex-wrap items-center gap-2">
          <AlertDialog
            v-if="service.allowedActions.includes('STOP')"
            :open="stopOpen"
            @update:open="openStopDialog"
          >
            <AlertDialogTrigger as-child>
              <Button
                variant="destructive"
                size="lg"
                :disabled="
                  history.inProgress.value || stopping || service.currentOperation !== null
                "
              >
                서비스 중지
              </Button>
            </AlertDialogTrigger>
            <AlertDialogContent class="sm:max-w-[500px]">
              <AlertDialogHeader>
                <AlertDialogTitle class="text-lg font-bold">서비스 중지</AlertDialogTitle>
                <AlertDialogDescription>
                  {{ service.name }}을(를) 중지합니다. 주소를 중지 안내 화면으로 바꾸고, 앱 타입에
                  따라 데이터를 백업한 뒤 실행을 멈춥니다.
                  <span v-if="service.reviewing">진행 중인 공개 심사는 자동 반려됩니다.</span>
                </AlertDialogDescription>
              </AlertDialogHeader>
              <div class="flex flex-col gap-1.5">
                <label for="stop-reason" class="font-medium">중지 사유</label>
                <Textarea
                  id="stop-reason"
                  v-model="stopReason"
                  :maxlength="REASON_MAX_LENGTH"
                  :aria-invalid="stopReasonError ? true : undefined"
                  :aria-describedby="
                    stopReasonError ? 'stop-reason-help stop-reason-error' : 'stop-reason-help'
                  "
                  placeholder="예: 사용 부서 요청으로 중지"
                />
                <p id="stop-reason-help" class="text-caption text-muted-foreground">
                  {{ stopReason.length }} / {{ REASON_MAX_LENGTH }}자
                </p>
                <p
                  v-if="stopReasonError"
                  id="stop-reason-error"
                  class="text-caption text-danger"
                  role="alert"
                >
                  {{ stopReasonError }}
                </p>
              </div>
              <p v-if="stopError" class="text-danger" role="alert">{{ stopError }}</p>
              <AlertDialogFooter>
                <AlertDialogCancel variant="secondary" :disabled="stopping">취소</AlertDialogCancel>
                <Button variant="destructive" :disabled="stopping" @click="submitStop">
                  {{ stopping ? '요청 중…' : '중지' }}
                </Button>
              </AlertDialogFooter>
            </AlertDialogContent>
          </AlertDialog>
        </div>
      </template>
    </PageHeader>

    <p
      v-if="notice"
      :class="notice.failed ? 'text-danger' : 'text-success'"
      :role="notice.failed ? 'alert' : 'status'"
    >
      {{ notice.text }}
    </p>

    <SectionCard title="처리 이력">
      <template v-if="history.inProgress.value" #actions>
        <StatusBadge tone="info">작업 진행 중</StatusBadge>
      </template>
      <LifecycleTimeline
        :events="history.events.value"
        :error="history.error.value"
        :loading="history.loading.value"
      />
    </SectionCard>
  </template>

  <p v-else-if="loadError" class="text-danger" role="alert">{{ loadError }}</p>
</template>
