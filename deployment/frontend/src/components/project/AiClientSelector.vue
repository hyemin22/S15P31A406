<script setup lang="ts">
import type { LauncherClient } from '@/lib/launcher'

const client = defineModel<LauncherClient>({ required: true })

const OPTIONS: { value: LauncherClient; text: string }[] = [
  { value: 'codex', text: 'Codex' },
  { value: 'claude', text: 'Claude Code' },
]
</script>

<template>
  <x-segment-button
    :model-value="client"
    :items="OPTIONS"
    label="사용할 AI 도구"
    @update:model-value="client = $event as LauncherClient"
  />
</template>
