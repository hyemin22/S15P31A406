<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ServiceDetail } from '@/api/service'
import { getServiceDetail } from '@/api/service'
import { ApiError, errorMessage } from '@/api/client'
import { stopService } from '@/api/lifecycle'
import { useLifecycleEvents } from '@/composables/useLifecycleEvents'
import { formatMonthDay, formatNumber, formatTime } from '@/lib/format'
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
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import { Textarea } from '@/components/ui/textarea'
import KpiItem from '@/components/common/KpiItem.vue'
import LifecycleTimeline from '@/components/common/LifecycleTimeline.vue'
import KpiStrip from '@/components/common/KpiStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

// 담당 현업자 변경과 리소스 한도(OPS-08)의 선택지.
// 백엔드 API가 아직 없어서 두 대화상자의 확인 버튼은 창만 닫습니다.
const OWNER_CANDIDATES = ['김철수 · 리테일영업팀', '이영희 · 물류팀', '최지연 · 인사팀']
const CPU_LIMITS = ['0.5 core (기본)', '1 core', '2 core']
const MEMORY_LIMITS = ['512MiB (기본)', '1GiB', '2GiB']
const REPLICAS = ['1 (기본)', '2']

const service = ref<ServiceDetail | null>(null)
const loaded = ref(false)
const owner = ref(OWNER_CANDIDATES[0])
const cpuLimit = ref(CPU_LIMITS[0])
const memoryLimit = ref(MEMORY_LIMITS[0])
const replicas = ref(REPLICAS[0])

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

const resourceText = computed(() => {
  if (!service.value) {
    return ''
  }
  const limit = service.value.resourceLimit
  return `CPU ${limit.cpuRequest} / ${limit.cpuLimit} · 메모리 ${limit.memoryRequestMib} / ${limit.memoryLimitMib}MiB · 복제 ${limit.replicas}`
})

// 가장 큰 값을 막대 높이 100%로 잡습니다. 모두 0이면 0으로 나누지 않게 1로 둡니다.
const maxVisitCount = computed(() =>
  Math.max(1, ...(service.value?.dailyVisitsLast7Days.map((visit) => visit.count) ?? [])),
)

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
          <Dialog>
            <DialogTrigger as-child>
              <Button variant="secondary" size="lg">담당 현업자 변경</Button>
            </DialogTrigger>
            <DialogContent class="gap-5 sm:max-w-[500px]">
              <DialogHeader>
                <DialogTitle class="text-lg font-bold">담당 현업자 변경</DialogTitle>
              </DialogHeader>
              <div class="flex flex-col gap-1.5">
                <label for="owner" class="font-medium">새 담당 현업자</label>
                <Select v-model="owner">
                  <SelectTrigger id="owner" class="h-11 w-full"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem
                      v-for="candidate in OWNER_CANDIDATES"
                      :key="candidate"
                      :value="candidate"
                    >
                      {{ candidate }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <DialogFooter>
                <DialogClose as-child><Button variant="secondary">취소</Button></DialogClose>
                <DialogClose as-child><Button>변경</Button></DialogClose>
              </DialogFooter>
            </DialogContent>
          </Dialog>

          <Dialog>
            <DialogTrigger as-child>
              <Button variant="secondary" size="lg">리소스 한도</Button>
            </DialogTrigger>
            <DialogContent class="gap-5 sm:max-w-[500px]">
              <DialogHeader>
                <DialogTitle class="text-lg font-bold">리소스 한도</DialogTitle>
              </DialogHeader>
              <div class="flex flex-col gap-1.5">
                <label for="cpu-limit" class="font-medium">CPU 상한</label>
                <Select v-model="cpuLimit">
                  <SelectTrigger id="cpu-limit" class="h-11 w-full"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem v-for="option in CPU_LIMITS" :key="option" :value="option">
                      {{ option }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <div class="flex flex-col gap-1.5">
                <label for="memory-limit" class="font-medium">메모리 상한</label>
                <Select v-model="memoryLimit">
                  <SelectTrigger id="memory-limit" class="h-11 w-full">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem v-for="option in MEMORY_LIMITS" :key="option" :value="option">
                      {{ option }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <div class="flex flex-col gap-1.5">
                <label for="replicas" class="font-medium">복제 수</label>
                <Select v-model="replicas">
                  <SelectTrigger id="replicas" class="h-11 w-full"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem v-for="option in REPLICAS" :key="option" :value="option">
                      {{ option }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </div>
              <DialogFooter>
                <DialogClose as-child><Button variant="secondary">취소</Button></DialogClose>
                <DialogClose as-child><Button>저장</Button></DialogClose>
              </DialogFooter>
            </DialogContent>
          </Dialog>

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

    <KpiStrip>
      <KpiItem
        label="상태"
        :value="service.health === 'UNHEALTHY' ? '장애' : '정상'"
        :value-class="service.health === 'UNHEALTHY' ? 'text-danger' : 'text-success'"
      />
      <KpiItem label="CPU" :value="String(service.cpuPercent)" unit="%" />
      <KpiItem label="메모리" :value="String(service.memoryPercent)" unit="%" />
      <KpiItem label="사용자 수 · 7일" :value="formatNumber(service.weeklyUsers)" unit="명" />
    </KpiStrip>

    <div class="grid gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <SectionCard title="일일 접속 · 최근 7일">
        <div class="flex h-[180px] items-end gap-3 pt-2" role="img" aria-label="최근 7일 일일 접속">
          <div
            v-for="visit in service.dailyVisitsLast7Days"
            :key="visit.date"
            class="flex h-full flex-1 flex-col items-center justify-end gap-1.5"
          >
            <em class="text-xs leading-[18px] font-medium not-italic tabular-nums">
              {{ formatNumber(visit.count) }}
            </em>
            <i
              class="block w-full max-w-12 rounded-t bg-primary"
              :style="{ height: `${(visit.count / maxVisitCount) * 100}%` }"
            />
            <span class="text-xs leading-[18px] text-muted-foreground">
              {{ formatMonthDay(visit.date) }}
            </span>
          </div>
        </div>
      </SectionCard>

      <SectionCard title="최근 오류">
        <template #actions>
          <StatusBadge :tone="service.errorCount24h > 0 ? 'danger' : 'neutral'">
            5xx {{ formatNumber(service.errorCount24h) }}건 · 24h
          </StatusBadge>
        </template>
        <div
          class="overflow-x-auto rounded-lg bg-code px-4 py-3 font-mono text-xs leading-[18px] text-code-foreground"
        >
          <div v-for="error in service.recentErrors" :key="error.occurredAt">
            <span class="mr-3 text-code-muted">{{ formatTime(error.occurredAt) }}</span>
            <span class="text-code-error">{{ error.status }}</span>
            {{ error.message }}
          </div>
        </div>
        <dl class="grid grid-cols-[max-content_minmax(0,1fr)]">
          <dt class="pr-6 text-muted-foreground">리소스</dt>
          <dd class="font-mono text-xs leading-[22px]">{{ resourceText }}</dd>
        </dl>
      </SectionCard>
    </div>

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
