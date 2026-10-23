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
const loaded = ref(false)

// 서비스 중지(OPS-06). 사유는 필수이고 500자까지입니다(기능 명세서 9.3.11).
// TODO(OPS-10): 상세 API가 생기면 버튼을 allowedActions로 그리고(관리자·상태별), 자동 반려 안내는
// reviewing일 때만 보여 줍니다(api.md §4). 지금은 상세가 표본 데이터라 항상 보여 주고 서버가 403·409로 막습니다.
const REASON_MAX_LENGTH = 500
const stopOpen = ref(false)
const stopReason = ref('')
const stopReasonError = ref<string | null>(null)
const stopError = ref<string | null>(null)
const stopping = ref(false)
const notice = ref<{ text: string; failed: boolean } | null>(null)

const history = useLifecycleEvents(computed(() => props.projectId))

// 202는 "시작됨"이므로, 진행 중이던 작업이 끝나면 처리 이력의 마지막 기록으로 결과를 알립니다(api.md §4).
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
    await history.reload()
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'reason') : undefined
    if (field) {
      stopReasonError.value = field.reason
    } else {
      stopError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
      // 409: 다른 작업이 먼저 시작됐거나 상태가 바뀌었으므로 이력을 다시 불러옵니다(api.md §3).
      if (error instanceof ApiError && error.status === 409) await history.reload()
    }
  } finally {
    stopping.value = false
  }
}

watch(
  () => props.projectId,
  async (projectId) => {
    loaded.value = false
    notice.value = null
    service.value = await getServiceDetail(projectId)
    loaded.value = true
  },
  { immediate: true },
)
</script>

<template>
  <template v-if="service">
    <PageHeader :title="service.name" :breadcrumbs="BREADCRUMBS">
      <template #description>
        <span class="text-xs text-muted-foreground">
          {{ service.department }} · {{ service.ownerName }} · {{ service.version }} ·
          <span class="font-mono">{{ service.domain }}</span>
        </span>
      </template>
      <template #actions>
        <div class="flex flex-wrap items-center gap-2">
          <AlertDialog :open="stopOpen" @update:open="openStopDialog">
            <AlertDialogTrigger as-child>
              <Button
                variant="destructive"
                size="lg"
                :disabled="history.inProgress.value || stopping"
              >
                서비스 중지
              </Button>
            </AlertDialogTrigger>
            <AlertDialogContent class="sm:max-w-[500px]">
              <AlertDialogHeader>
                <AlertDialogTitle class="text-lg font-bold">서비스 중지</AlertDialogTitle>
                <AlertDialogDescription>
                  {{ service.name }}을(를) 중지합니다. 주소를 중지 안내 화면으로 바꾸고, 앱 타입에
                  따라 데이터를 백업한 뒤 실행을 멈춥니다. 진행 중인 공개 심사가 있으면 자동
                  반려됩니다.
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

  <p v-else-if="loaded" class="text-muted-foreground">서비스를 찾을 수 없습니다.</p>
</template>
