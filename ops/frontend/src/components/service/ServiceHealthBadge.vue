<script setup lang="ts">
import type { HealthStatus } from '@/api/service'
import StatusBadge from '@/components/common/StatusBadge.vue'

defineProps<{
  health: HealthStatus
}>()
</script>

<template>
  <StatusBadge v-if="health === 'UNHEALTHY'" tone="danger">장애</StatusBadge>
  <StatusBadge v-else tone="success">정상</StatusBadge>
</template>
