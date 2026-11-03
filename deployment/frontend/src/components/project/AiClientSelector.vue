<script setup lang="ts">
import { useId } from 'vue'
import type { LauncherClient } from '@/lib/launcher'

const client = defineModel<LauncherClient>({ required: true })
withDefaults(defineProps<{ label?: string }>(), { label: '사용할 AI 도구' })
const inputId = useId()

const OPTIONS: { value: LauncherClient; text: string }[] = [
  { value: 'codex', text: 'Codex' },
  { value: 'claude', text: 'Claude Code' },
]

function selectClient(value: unknown) {
  if (value === 'codex' || value === 'claude') client.value = value
}
</script>

<template>
  <x-box contents-gap="small">
    <x-input-label :for="inputId">{{ label }}</x-input-label>
    <x-dropdown
      :id="inputId"
      :model-value="client"
      :items="OPTIONS"
      :aria-label="label"
      @update:model-value="selectClient"
    />
  </x-box>
</template>
