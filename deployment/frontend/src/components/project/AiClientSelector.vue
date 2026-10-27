<script setup lang="ts">
import { Button } from '@/components/ui/button'
import type { LauncherClient } from '@/lib/launcher'

const client = defineModel<LauncherClient>({ required: true })
</script>

<template>
  <div role="group" aria-label="사용할 AI 도구" class="flex gap-2">
    <Button
      v-for="option in ['codex', 'claude'] as const"
      :key="option"
      :variant="client === option ? 'default' : 'outline'"
      :aria-pressed="client === option"
      class="flex-1"
      @click="client = option"
    >
      {{ option === 'claude' ? 'Claude Code' : 'Codex' }}
    </Button>
  </div>
</template>
