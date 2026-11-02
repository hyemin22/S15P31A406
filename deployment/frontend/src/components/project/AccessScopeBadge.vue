<script setup lang="ts">
import type { AccessScope } from '@/api/project'

withDefaults(
  defineProps<{
    scope: AccessScope
    size?: 'small' | 'medium'
  }>(),
  { size: 'medium' },
)
</script>

<template>
  <!-- 운영 주소의 공개 범위(S15P31A406-424). 사내 전체는 「공개」, 부서 · 사용자를 고른 범위는 「일부 공개」입니다. -->
  <x-badge v-if="scope === 'LIMITED'" color="warning" :size="size">일부 공개</x-badge>
  <x-badge v-else color="primary" :size="size">공개</x-badge>
</template>
