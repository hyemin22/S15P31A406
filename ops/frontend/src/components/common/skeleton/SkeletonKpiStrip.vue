<script setup lang="ts">
import KpiStrip from '../KpiStrip.vue'

// 요약 카드(KpiStrip) 스켈레톤: 칸마다 이름과 숫자
withDefaults(defineProps<{ count?: number }>(), { count: 4 })
</script>

<template>
  <KpiStrip>
    <x-card v-for="item in count" :key="item">
      <x-skeleton width="48px" height="16px" />
      <x-skeleton width="64px" height="32px" />
    </x-card>
  </KpiStrip>
</template>
