<script setup lang="ts">
import { computed } from 'vue'
import type { DailyVisit } from '@/api/service'
import { formatMonthDay, formatNumber } from '@/lib/format'

const props = defineProps<{
  visits: DailyVisit[]
}>()

// 가장 큰 값을 막대 높이 100%로 잡습니다. 모두 0이면 0으로 나누지 않게 1로 둡니다.
const maxCount = computed(() => Math.max(1, ...props.visits.map((visit) => visit.count)))
</script>

<template>
  <div class="flex h-[180px] items-end gap-3 pt-2" role="img" aria-label="최근 7일 일일 접속">
    <div
      v-for="visit in visits"
      :key="visit.date"
      class="flex h-full flex-1 flex-col items-center justify-end gap-1.5"
    >
      <em class="text-xs leading-[18px] font-medium not-italic tabular-nums">
        {{ formatNumber(visit.count) }}
      </em>
      <i
        class="block w-full max-w-12 rounded-t bg-primary"
        :style="{ height: `${(visit.count / maxCount) * 100}%` }"
      />
      <span class="text-xs leading-[18px] text-muted-foreground">
        {{ formatMonthDay(visit.date) }}
      </span>
    </div>
  </div>
</template>
