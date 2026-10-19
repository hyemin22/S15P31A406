<script setup lang="ts">
import { Card } from '@/components/ui/card'
</script>

<template>
  <Card
    class="flex-row flex-wrap gap-0 overflow-hidden rounded-[10px] py-0 shadow-none ring-border"
  >
    <slot />
  </Card>
</template>
