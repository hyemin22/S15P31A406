<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import type { HealthStatus, ServiceOverview, ServiceSummary } from '@/api/service'
import { getServiceOverview, getServices } from '@/api/service'
import { formatHourMinute, formatMonthDay, formatNumber } from '@/lib/format'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { Card } from '@/components/ui/card'
import KpiItem from '@/components/common/KpiItem.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

// reka-ui Select는 빈 문자열을 값으로 쓸 수 없어 '전체'를 별도 값으로 둡니다.
const ALL = 'ALL'

const router = useRouter()
const services = ref<ServiceSummary[]>([])
const overview = ref<ServiceOverview | null>(null)
const healthFilter = ref<HealthStatus | null>(null)
const departmentFilter = ref(ALL)
const ownerFilter = ref(ALL)

const departments = computed(() => [...new Set(services.value.map((s) => s.department))])
const owners = computed(() => [...new Set(services.value.map((s) => s.ownerName))])

const filteredServices = computed(() =>
  services.value.filter(
    (service) =>
      (!healthFilter.value || service.health === healthFilter.value) &&
      (departmentFilter.value === ALL || service.department === departmentFilter.value) &&
      (ownerFilter.value === ALL || service.ownerName === ownerFilter.value),
  ),
)

function selectHealth(health: HealthStatus | null) {
  healthFilter.value = health
}

function openDetail(projectId: number) {
  router.push({ name: 'service-detail', params: { projectId } })
}

onMounted(async () => {
  const [serviceList, summary] = await Promise.all([getServices(), getServiceOverview()])
  services.value = serviceList
  overview.value = summary
})
</script>

<template>
  <PageHeader title="운영 현황">
    <template #actions>
      <span v-if="overview" class="text-xs text-muted-foreground">
        헬스체크 30초 간격 · {{ formatMonthDay(overview.checkedAt) }}
        {{ formatHourMinute(overview.checkedAt) }}
      </span>
    </template>
  </PageHeader>

  <Card
    v-if="overview"
    class="flex-row flex-wrap gap-0 overflow-hidden rounded-[10px] py-0 shadow-none ring-border"
  >
    <KpiItem
      label="전체 서비스"
      :value="formatNumber(overview.totalCount)"
      unit="개"
      selectable
      :active="healthFilter === null"
      @select="selectHealth(null)"
    />
    <KpiItem
      label="정상"
      :value="formatNumber(overview.healthyCount)"
      unit="개"
      selectable
      :active="healthFilter === 'HEALTHY'"
      @select="selectHealth('HEALTHY')"
    />
    <KpiItem
      label="장애"
      :value="formatNumber(overview.unhealthyCount)"
      unit="개"
      value-class="text-danger"
      selectable
      :active="healthFilter === 'UNHEALTHY'"
      @select="selectHealth('UNHEALTHY')"
    />
    <KpiItem
      label="비활성"
      :value="formatNumber(overview.inactiveCount)"
      unit="개"
      :to="{ name: 'inactive-services' }"
    />
  </Card>

  <SectionCard title="서비스" body-class="p-0">
    <template #actions>
      <div class="flex flex-wrap items-center gap-2">
        <Select v-model="departmentFilter">
          <SelectTrigger class="h-9 bg-card" aria-label="부서">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem :value="ALL">전체 부서</SelectItem>
            <SelectItem v-for="department in departments" :key="department" :value="department">
              {{ department }}
            </SelectItem>
          </SelectContent>
        </Select>
        <Select v-model="ownerFilter">
          <SelectTrigger class="h-9 bg-card" aria-label="현업자">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem :value="ALL">전체 현업자</SelectItem>
            <SelectItem v-for="owner in owners" :key="owner" :value="owner">
              {{ owner }}
            </SelectItem>
          </SelectContent>
        </Select>
      </div>
    </template>

    <Table class="text-[15px]">
      <TableHeader class="bg-table-head">
        <TableRow class="hover:bg-transparent">
          <TableHead class="px-6 text-[13px] text-muted-foreground">서비스</TableHead>
          <TableHead class="px-6 text-[13px] text-muted-foreground">부서 · 현업자</TableHead>
          <TableHead class="px-6 text-[13px] text-muted-foreground">상태</TableHead>
          <TableHead class="px-6 text-right text-[13px] text-muted-foreground">CPU</TableHead>
          <TableHead class="px-6 text-right text-[13px] text-muted-foreground">메모리</TableHead>
          <TableHead class="px-6 text-right text-[13px] text-muted-foreground">5xx(24h)</TableHead>
          <TableHead class="px-6 text-right text-[13px] text-muted-foreground">일일 접속</TableHead>
          <TableHead class="px-6 text-right text-[13px] text-muted-foreground">
            마지막 접속
          </TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow
          v-for="service in filteredServices"
          :key="service.projectId"
          class="cursor-pointer"
          @click="openDetail(service.projectId)"
        >
          <TableCell class="px-6 py-3">
            <RouterLink
              :to="{ name: 'service-detail', params: { projectId: service.projectId } }"
              class="font-bold hover:underline"
              @click.stop
            >
              {{ service.name }}
            </RouterLink>
          </TableCell>
          <TableCell class="px-6 py-3"
            >{{ service.department }} · {{ service.ownerName }}</TableCell
          >
          <TableCell class="px-6 py-3">
            <StatusBadge v-if="service.health === 'UNHEALTHY'" tone="danger">장애</StatusBadge>
            <StatusBadge v-else tone="success">정상</StatusBadge>
          </TableCell>
          <TableCell
            class="px-6 py-3 text-right tabular-nums"
            :class="service.health === 'UNHEALTHY' && 'text-danger'"
          >
            {{ service.cpuPercent }}%
          </TableCell>
          <TableCell class="px-6 py-3 text-right tabular-nums">
            {{ service.memoryPercent }}%
          </TableCell>
          <TableCell
            class="px-6 py-3 text-right tabular-nums"
            :class="service.health === 'UNHEALTHY' && 'font-bold text-danger'"
          >
            {{ formatNumber(service.errorCount24h) }}
          </TableCell>
          <TableCell class="px-6 py-3 text-right tabular-nums">
            {{ formatNumber(service.dailyVisits) }}
          </TableCell>
          <TableCell class="px-6 py-3 text-right tabular-nums">
            {{ service.lastAccessedAt ? formatMonthDay(service.lastAccessedAt) : '-' }}
          </TableCell>
        </TableRow>
        <TableEmpty v-if="filteredServices.length === 0" :colspan="8">
          조건에 맞는 서비스가 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>
  </SectionCard>
</template>
