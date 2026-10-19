<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ServiceDetail } from '@/api/service'
import { getServiceDetail } from '@/api/service'
import { formatNumber, formatTime } from '@/lib/format'
import KpiItem from '@/components/common/KpiItem.vue'
import KpiStrip from '@/components/common/KpiStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import DailyVisitChart from '@/components/service/DailyVisitChart.vue'
import ServiceActions from '@/components/service/ServiceActions.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

const service = ref<ServiceDetail | null>(null)
const loaded = ref(false)

const resourceText = computed(() => {
  if (!service.value) {
    return ''
  }
  const limit = service.value.resourceLimit
  return `CPU ${limit.cpuRequest} / ${limit.cpuLimit} · 메모리 ${limit.memoryRequestMib} / ${limit.memoryLimitMib}MiB · 복제 ${limit.replicas}`
})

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
        <ServiceActions :service-name="service.name" />
      </template>
    </PageHeader>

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
        <DailyVisitChart :visits="service.dailyVisitsLast7Days" />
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
