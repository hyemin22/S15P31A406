<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { InactiveService, LifecycleEvent, LifecycleStage } from '@/api/lifecycle'
import { getInactiveServices, getLifecycleEvents } from '@/api/lifecycle'
import { formatMonthDay } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LifecycleStageBadge from '@/components/lifecycle/LifecycleStageBadge.vue'
import LifecycleTimeline from '@/components/lifecycle/LifecycleTimeline.vue'

interface StageInfo {
  stage: LifecycleStage
  title: string
  rule: string
}

// 30일 미접속 감지 → 현업자 알림 → 7일 무응답 중지(S3 백업) → 30일 후 보관 → 60일 후 폐기
const STAGES: StageInfo[] = [
  { stage: 'DETECTED', title: '감지', rule: '30일 미접속' },
  { stage: 'NOTIFIED', title: '현업자 알림', rule: '' },
  { stage: 'STOPPED', title: '중지', rule: '7일 무응답' },
  { stage: 'ARCHIVED', title: '보관', rule: '중지 30일 후' },
  { stage: 'DISPOSED', title: '폐기', rule: '보관 60일 후' },
]

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

const services = ref<InactiveService[]>([])
const selectedStage = ref<LifecycleStage>('NOTIFIED')
const selectedProjectId = ref<number | null>(null)
const events = ref<LifecycleEvent[]>([])

const stageServices = computed(() =>
  services.value.filter((service) => service.stage === selectedStage.value),
)
const selectedStageTitle = computed(
  () => STAGES.find((info) => info.stage === selectedStage.value)?.title ?? '',
)
const selectedService = computed(() =>
  services.value.find((service) => service.projectId === selectedProjectId.value),
)

function countOf(stage: LifecycleStage): number {
  return services.value.filter((service) => service.stage === stage).length
}

function selectStage(stage: LifecycleStage) {
  selectedStage.value = stage
  selectedProjectId.value = stageServices.value[0]?.projectId ?? null
}

/** 단계에 따라 서비스 이름 아래에 보여 줄 설명 */
function describe(service: InactiveService): string {
  const changedAt = formatMonthDay(service.stageChangedAt)
  if (service.stage === 'STOPPED') {
    return `${changedAt} 중지 · S3 백업 완료`
  }
  if (service.stage === 'ARCHIVED') {
    return `${changedAt} 보관 · 설정·이미지 보존`
  }
  return `마지막 접속 ${formatMonthDay(service.lastAccessedAt)}`
}

watch(selectedProjectId, async (projectId) => {
  events.value = projectId === null ? [] : await getLifecycleEvents(projectId)
})

onMounted(async () => {
  services.value = await getInactiveServices()
  selectStage(selectedStage.value)
})
</script>

<template>
  <PageHeader title="비활성 서비스" :breadcrumbs="BREADCRUMBS" />

  <div class="grid grid-cols-1 gap-2 md:grid-cols-5" role="group" aria-label="처리 단계">
    <button
      v-for="info in STAGES"
      :key="info.stage"
      type="button"
      :aria-pressed="selectedStage === info.stage"
      :class="
        cn(
          'flex flex-col rounded-lg bg-card px-4 py-3 text-left ring-1 ring-border ring-inset hover:bg-muted',
          selectedStage === info.stage && 'bg-primary/5 ring-2 ring-primary hover:bg-primary/5',
        )
      "
      @click="selectStage(info.stage)"
    >
      <span class="text-[13px] leading-5 text-muted-foreground">
        {{ info.title }}<template v-if="info.rule"> · {{ info.rule }}</template>
      </span>
      <b class="text-2xl leading-9 font-bold tabular-nums">{{ countOf(info.stage) }}</b>
    </button>
  </div>

  <div class="grid gap-4 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
    <SectionCard :title="selectedStageTitle" body-class="p-0">
      <Table class="text-[15px]">
        <TableHeader class="bg-table-head">
          <TableRow class="hover:bg-transparent">
            <TableHead class="px-6 text-[13px] text-muted-foreground">서비스</TableHead>
            <TableHead class="px-6 text-[13px] text-muted-foreground">현업자</TableHead>
            <TableHead class="px-6 text-[13px] text-muted-foreground">상태</TableHead>
            <TableHead class="px-6"><span class="sr-only">작업</span></TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow
            v-for="service in stageServices"
            :key="service.projectId"
            :data-state="service.projectId === selectedProjectId ? 'selected' : undefined"
            class="cursor-pointer"
            @click="selectedProjectId = service.projectId"
          >
            <TableCell class="px-6 py-3">
              <b class="font-medium">{{ service.name }}</b>
              <div class="text-[13px] leading-5 text-muted-foreground">{{ describe(service) }}</div>
            </TableCell>
            <TableCell class="px-6 py-3">{{ service.ownerName }}</TableCell>
            <TableCell class="px-6 py-3"><LifecycleStageBadge :service="service" /></TableCell>
            <TableCell class="px-6 py-3 text-right">
              <!-- 재알림·재시작(LC-04)은 백엔드 API가 생기면 연결합니다. -->
              <Button v-if="service.stage === 'NOTIFIED'" variant="secondary" size="sm" @click.stop>
                재알림
              </Button>
              <Button
                v-else-if="service.stage === 'STOPPED' || service.stage === 'ARCHIVED'"
                variant="secondary"
                size="sm"
                @click.stop
              >
                재시작
              </Button>
            </TableCell>
          </TableRow>
          <TableEmpty v-if="stageServices.length === 0" :colspan="4">
            해당 단계의 서비스가 없습니다.
          </TableEmpty>
        </TableBody>
      </Table>
    </SectionCard>

    <SectionCard :title="selectedService ? `${selectedService.name} 처리 이력` : '처리 이력'">
      <LifecycleTimeline v-if="events.length" :events="events" />
      <p v-else class="text-muted-foreground">처리 이력이 없습니다.</p>
    </SectionCard>
  </div>
</template>
