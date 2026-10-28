<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { HistoryIcon } from '@lucide/vue'
import type { AppType, CleanupItem, CleanupStage, Operation } from '@/api/lifecycle'
import { errorMessage } from '@/api/client'
import { getCleanupList } from '@/api/lifecycle'
import { useLifecycleEvents } from '@/composables/useLifecycleEvents'
import { formatMonthDay } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import LifecycleTimeline from '@/components/common/LifecycleTimeline.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

interface StageInfo {
  title: string
  rule: string
  /** 단계 진입일 열 이름 */
  enteredLabel: string
  /** 다음 단계 예정일 열 이름 */
  nextLabel: string
}

// 기능 명세서 9.3.13: 비활성(파생) → 중지 → 30일 뒤 보관 → 60일 뒤 폐기 → 90일 뒤 백업 삭제
const STAGE_INFO: Record<CleanupStage, StageInfo> = {
  INACTIVE: {
    title: '비활성',
    rule: '30일 미접속',
    enteredLabel: '감지일',
    nextLabel: '응답 기한',
  },
  STOPPED: {
    title: '중지',
    rule: '30일 뒤 보관',
    enteredLabel: '중지일',
    nextLabel: '보관 예정일',
  },
  ARCHIVED: {
    title: '보관',
    rule: '60일 뒤 폐기',
    enteredLabel: '보관일',
    nextLabel: '폐기 예정일',
  },
  DISPOSED: {
    title: '폐기',
    rule: '90일 뒤 백업 삭제',
    enteredLabel: '폐기일',
    nextLabel: '백업 삭제일',
  },
}
const STAGES: CleanupStage[] = ['INACTIVE', 'STOPPED', 'ARCHIVED', 'DISPOSED']

const TYPE_LABEL: Record<AppType, string> = {
  STATIC_WEBSITE: '정적 웹',
  FE_ONLY: '프론트엔드',
  FE_BE: '프론트엔드 + 백엔드',
  FE_BE_DB: '프론트엔드 + 백엔드 + DB',
}

const OPERATION_LABEL: Record<Operation, string> = {
  STOP: '중지',
  RESTART: '재시작',
  ARCHIVE: '보관',
  RESTORE: '복구',
  DISPOSE: '폐기',
}

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]
const PAGE_SIZE = 20
// 남은 일수가 이 값 이하면 강조합니다(기능 명세서 9.3.13).
const URGENT_DAYS = 3

const route = useRoute()
const router = useRouter()

// 단계와 페이지는 새로고침·공유 후에도 남도록 라우트 쿼리에 둡니다(code.md §3).
const selectedStage = computed<CleanupStage>(
  () => STAGES.find((stage) => stage === route.query.stage) ?? 'INACTIVE',
)
const page = computed(() => Math.max(1, Math.floor(Number(route.query.page)) || 1))
const stageInfo = computed(() => STAGE_INFO[selectedStage.value])

const counts = ref<Partial<Record<CleanupStage, number>>>({})
/** 단계별 개수를 처음 세는 동안에만 숫자 자리에 스켈레톤을 둡니다. 실패한 단계는 「-」로 남습니다. */
const countsLoaded = ref(false)
const items = ref<CleanupItem[]>([])
const totalCount = ref(0)
const listError = ref<string | null>(null)
const loading = ref(false)
const selectedProjectId = ref<number | null>(null)
const selectedItem = computed(() =>
  items.value.find((item) => item.projectId === selectedProjectId.value),
)
const pageCount = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))

const history = useLifecycleEvents(selectedProjectId)
// 단계·페이지를 빠르게 바꿀 때 늦게 온 이전 응답이 목록을 덮지 않게 마지막 요청만 반영합니다.
let listSeq = 0

function selectStage(stage: CleanupStage) {
  router.replace({ query: { stage } })
}

function goToPage(next: number) {
  router.replace({ query: { stage: selectedStage.value, page: String(next) } })
}

/** 다음 단계 예정일 칸의 남은 일수 문구 */
function daysLeftText(daysLeft: number): string {
  if (daysLeft > 0) return `${daysLeft}일 남음`
  if (daysLeft === 0) return '오늘'
  return `${-daysLeft}일 지남`
}

async function loadCounts() {
  const results = await Promise.allSettled(
    STAGES.map((stage) => getCleanupList({ stage, page: 1, size: 1 })),
  )
  countsLoaded.value = true
  // 실패한 단계는 이전 값을 그대로 둡니다.
  counts.value = {
    ...counts.value,
    ...Object.fromEntries(
      STAGES.flatMap((stage, index) => {
        const result = results[index]
        return result?.status === 'fulfilled' ? [[stage, result.value.totalCount]] : []
      }),
    ),
  }
}

async function loadList() {
  const seq = ++listSeq
  const stage = selectedStage.value
  // 다른 단계의 행이 새 단계의 열 이름 아래에 남지 않게 먼저 비웁니다.
  items.value = []
  loading.value = true
  listError.value = null
  try {
    const result = await getCleanupList({ stage, page: page.value, size: PAGE_SIZE })
    if (seq !== listSeq) return
    items.value = result.items
    totalCount.value = result.totalCount
    counts.value = { ...counts.value, [stage]: result.totalCount }
    // 다시 불러와도 고른 앱이 목록에 남아 있으면 그대로 둡니다.
    if (!result.items.some((item) => item.projectId === selectedProjectId.value)) {
      selectedProjectId.value = result.items[0]?.projectId ?? null
    }
  } catch (error) {
    if (seq !== listSeq) return
    totalCount.value = 0
    selectedProjectId.value = null
    listError.value = errorMessage(error)
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

watch([selectedStage, page], loadList, { immediate: true })
loadCounts()

// 고른 앱의 작업이 끝나면 단계가 바뀌었을 수 있으므로 목록과 개수를 다시 불러옵니다.
watch(history.inProgress, (now, before) => {
  if (!before || now) return
  loadList()
  loadCounts()
})
</script>

<template>
  <PageHeader title="비활성 서비스" :breadcrumbs="BREADCRUMBS" />

  <div class="grid grid-cols-1 gap-2 md:grid-cols-4" role="group" aria-label="정리 단계">
    <button
      v-for="stage in STAGES"
      :key="stage"
      type="button"
      :aria-pressed="selectedStage === stage"
      :class="
        cn(
          'flex flex-col rounded-lg bg-card px-4 py-3 text-left ring-1 ring-border ring-inset hover:bg-muted',
          selectedStage === stage && 'bg-primary/5 ring-2 ring-primary hover:bg-primary/5',
        )
      "
      @click="selectStage(stage)"
    >
      <span class="text-caption text-muted-foreground">
        {{ STAGE_INFO[stage].title }} · {{ STAGE_INFO[stage].rule }}
      </span>
      <Skeleton
        v-if="!countsLoaded && counts[stage] === undefined"
        class="my-1.5 h-6 w-8"
        aria-hidden="true"
      />
      <b v-else class="text-2xl leading-9 font-bold tabular-nums">{{ counts[stage] ?? '-' }}</b>
    </button>
  </div>

  <!-- 표가 가로로 넘치지 않을 만큼(표 칸 740px 안팎) 넓을 때만 처리 이력을 옆에 둡니다. 그보다 좁으면 아래에 둡니다. -->
  <div class="grid gap-4 2xl:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
    <SectionCard :title="stageInfo.title" body-class="p-0">
      <p v-if="listError" class="p-6 text-danger" role="alert">{{ listError }}</p>
      <Table v-else :aria-busy="loading">
        <TableHeader>
          <TableRow>
            <TableHead>서비스</TableHead>
            <TableHead>담당자</TableHead>
            <TableHead>{{ stageInfo.enteredLabel }}</TableHead>
            <TableHead>{{ stageInfo.nextLabel }}</TableHead>
            <TableHead>상태</TableHead>
            <TableHead><span class="sr-only">처리 이력</span></TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow
            v-for="item in items"
            :key="item.projectId"
            :data-state="item.projectId === selectedProjectId ? 'selected' : undefined"
            class="cursor-pointer data-[state=selected]:bg-primary/5"
            @click="selectedProjectId = item.projectId"
          >
            <TableCell>
              <RouterLink
                :to="{ name: 'service-detail', params: { projectId: item.projectId } }"
                class="font-medium hover:underline"
                @click.stop
              >
                {{ item.name }}
              </RouterLink>
              <div class="flex flex-wrap items-center gap-1 text-caption text-muted-foreground">
                {{ TYPE_LABEL[item.type] }}
                <StatusBadge v-for="env in item.environments" :key="env" tone="neutral">
                  {{ env }}
                </StatusBadge>
              </div>
            </TableCell>
            <TableCell>
              {{ item.owner.name }}
              <span v-if="item.owner.retired" class="text-caption text-muted-foreground">
                (퇴사)
              </span>
            </TableCell>
            <TableCell>{{ item.enteredOn ? formatMonthDay(item.enteredOn) : '-' }}</TableCell>
            <TableCell>
              <template v-if="item.nextStageOn && item.daysLeft !== null">
                {{ formatMonthDay(item.nextStageOn) }}
                <div
                  :class="
                    cn(
                      'text-caption',
                      item.daysLeft <= URGENT_DAYS
                        ? 'font-medium text-danger'
                        : 'text-muted-foreground',
                    )
                  "
                >
                  {{ daysLeftText(item.daysLeft) }}
                </div>
              </template>
              <span v-else-if="selectedStage === 'INACTIVE'" class="text-muted-foreground">
                알림 대기
              </span>
              <template v-else>-</template>
              <div v-if="item.notifiedOn" class="text-caption text-muted-foreground">
                알림 {{ formatMonthDay(item.notifiedOn) }}
              </div>
            </TableCell>
            <TableCell>
              <div class="flex flex-wrap gap-1">
                <StatusBadge v-if="item.currentOperation" tone="info">
                  {{ OPERATION_LABEL[item.currentOperation.operation] }} 진행 중
                </StatusBadge>
                <StatusBadge v-if="item.autoStopHalted" tone="danger">수동 조치 필요</StatusBadge>
                <StatusBadge v-else-if="item.lastOperationFailed" tone="danger">실패</StatusBadge>
              </div>
            </TableCell>
            <TableCell class="text-right">
              <!-- 행 클릭은 마우스용이고, 키보드로도 고를 수 있게 버튼을 둡니다(code.md §2). -->
              <Button
                variant="secondary"
                size="icon-sm"
                :aria-label="`${item.name} 처리 이력 보기`"
                title="처리 이력"
                @click.stop="selectedProjectId = item.projectId"
              >
                <HistoryIcon aria-hidden="true" />
              </Button>
            </TableCell>
          </TableRow>
          <SkeletonTableRows
            v-if="loading && items.length === 0"
            :columns="6"
            label="서비스 목록을 불러오는 중"
          />
          <TableEmpty v-else-if="!loading && items.length === 0" :colspan="6">
            해당 단계의 서비스가 없습니다.
          </TableEmpty>
        </TableBody>
      </Table>
      <div
        v-if="pageCount > 1 || page > 1"
        class="flex items-center justify-end gap-2 border-t px-6 py-3 text-caption"
      >
        <Button variant="secondary" size="sm" :disabled="page <= 1" @click="goToPage(page - 1)">
          이전
        </Button>
        <span class="tabular-nums">{{ page }} / {{ pageCount }}</span>
        <Button
          variant="secondary"
          size="sm"
          :disabled="page >= pageCount"
          @click="goToPage(page + 1)"
        >
          다음
        </Button>
      </div>
    </SectionCard>

    <SectionCard :title="selectedItem ? `${selectedItem.name} 처리 이력` : '처리 이력'">
      <LifecycleTimeline
        :events="history.events.value"
        :error="history.error.value"
        :loading="history.loading.value"
      />
    </SectionCard>
  </div>
</template>
