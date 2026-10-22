<script setup lang="ts">
import { Card } from '@/components/ui/card'

// 요약 띠: KpiItem 칸을 가로로 이어 붙이는 카드. 운영 현황과 서비스 상세가 함께 씁니다.
</script>

<template>
  <Card class="flex-row flex-wrap gap-0 overflow-hidden rounded-xl py-0 shadow-none ring-border">
    <slot />
  </Card>
</template>
