<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ServiceDetail } from '@/api/service'
import { getServiceDetail } from '@/api/service'
import { formatMonthDay, formatNumber, formatTime } from '@/lib/format'
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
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
import KpiItem from '@/components/common/KpiItem.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

// 담당 현업자 변경, 리소스 한도(OPS-08), 서비스 중지(OPS-06)의 선택지.
// 백엔드 API가 아직 없어서 대화상자의 확인 버튼은 창만 닫습니다.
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

          <AlertDialog>
            <AlertDialogTrigger as-child>
              <Button variant="destructive" size="lg">서비스 중지</Button>
            </AlertDialogTrigger>
            <AlertDialogContent class="sm:max-w-[500px]">
              <AlertDialogHeader>
                <AlertDialogTitle class="text-lg font-bold">서비스 중지</AlertDialogTitle>
                <AlertDialogDescription>
                  {{ service.name }}을(를) 중지합니다. 중지 전에 앱 DB를 S3에 백업하고, 현업자에게
                  알립니다.
                </AlertDialogDescription>
              </AlertDialogHeader>
              <AlertDialogFooter>
                <AlertDialogCancel variant="secondary">취소</AlertDialogCancel>
                <AlertDialogAction class="bg-destructive text-white hover:bg-destructive/90">
                  백업 후 중지
                </AlertDialogAction>
              </AlertDialogFooter>
            </AlertDialogContent>
          </AlertDialog>
        </div>
      </template>
    </PageHeader>

    <Card
      class="flex-row flex-wrap gap-0 overflow-hidden rounded-[10px] py-0 shadow-none ring-border"
    >
      <KpiItem
        label="상태"
        :value="service.health === 'UNHEALTHY' ? '장애' : '정상'"
        :value-class="service.health === 'UNHEALTHY' ? 'text-danger' : 'text-success'"
      />
      <KpiItem label="CPU" :value="String(service.cpuPercent)" unit="%" />
      <KpiItem label="메모리" :value="String(service.memoryPercent)" unit="%" />
      <KpiItem label="사용자 수 · 7일" :value="formatNumber(service.weeklyUsers)" unit="명" />
    </Card>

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
  </template>

  <p v-else-if="loaded" class="text-muted-foreground">서비스를 찾을 수 없습니다.</p>
</template>
