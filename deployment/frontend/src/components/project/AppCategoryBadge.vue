<script setup lang="ts">
import type { AppCategory } from '@/api/project'
import { APP_CATEGORY_LABELS } from '@/api/project'
import { Badge } from '@/components/ui/badge'

defineProps<{
  category: AppCategory
}>()
</script>

<template>
  <!-- 앱 단계 배지와 같은 높이로 나란히 둡니다. -->
  <Badge variant="secondary" class="h-[26px] rounded-md border-0 px-2.5 text-caption font-medium">
    {{ APP_CATEGORY_LABELS[category] }}
  </Badge>
</template>
