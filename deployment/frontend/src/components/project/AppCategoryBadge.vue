<script setup lang="ts">
import type { AppCategory } from '@/api/project'
import { APP_CATEGORY_LABELS } from '@/api/project'

defineProps<{
  category: AppCategory
}>()
</script>

<template>
  <!-- 앱 단계 배지와 같은 높이로 나란히 둡니다. 분류는 상태가 아니므로 중립 색입니다. -->
  <x-badge color="neutral">{{ APP_CATEGORY_LABELS[category] }}</x-badge>
</template>
