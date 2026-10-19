<script setup lang="ts">
import type { LifecycleEvent } from '@/api/lifecycle'
import { cn } from '@/lib/utils'

defineProps<{
  events: LifecycleEvent[]
}>()

const DOT_CLASS: Record<LifecycleEvent['state'], string> = {
  DONE: 'bg-primary',
  WARNING: 'bg-warning',
  PENDING: 'bg-card ring-1 ring-inset ring-input',
}
</script>

<template>
  <ol class="flex flex-col">
    <li
      v-for="(event, index) in events"
      :key="event.title"
      class="relative grid grid-cols-[16px_minmax(0,1fr)] gap-3 pb-4 last:pb-0"
    >
      <span
        :class="cn('relative z-10 mt-1.5 ml-[3px] size-2.5 rounded-full', DOT_CLASS[event.state])"
        aria-hidden="true"
      />
      <span
        v-if="index < events.length - 1"
        :class="
          cn(
            'absolute top-5 bottom-0 left-[7px] w-0.5',
            event.state === 'DONE' ? 'bg-primary' : 'bg-border',
          )
        "
        aria-hidden="true"
      />
      <div>
        <b class="font-medium">{{ event.title }}</b>
        <div v-if="event.detail" class="text-[13px] leading-5 text-muted-foreground">
          {{ event.detail }}
        </div>
      </div>
    </li>
  </ol>
</template>
