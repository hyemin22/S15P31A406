<script setup lang="ts">
import { useId } from 'vue'
import type { ButtonVariants } from '@/components/ui/button'
import { Button } from '@/components/ui/button'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from '@/components/ui/tooltip'

defineProps<{
  reason: string
  size?: ButtonVariants['size']
}>()

/**
 * 누를 수 없는 버튼. 이유는 늘 보이는 글자 대신 마우스를 올리거나 키보드로 포커스하면 툴팁으로 보여 줍니다.
 * disabled 버튼은 포인터 · 포커스 이벤트를 받지 않아 툴팁이 뜨지 않으므로 aria-disabled로 비활성을 알리고,
 * 화면 낭독기에는 숨긴 이유 글자를 aria-describedby로 늘 연결합니다.
 */
const reasonId = useId()
</script>

<template>
  <TooltipProvider>
    <Tooltip>
      <TooltipTrigger as-child>
        <Button
          type="button"
          variant="outline"
          :size="size"
          aria-disabled="true"
          :aria-describedby="reasonId"
          class="cursor-not-allowed opacity-50 hover:bg-background active:not-aria-[haspopup]:translate-y-0"
          @click.prevent
        >
          <slot />
        </Button>
      </TooltipTrigger>
      <TooltipContent>{{ reason }}</TooltipContent>
    </Tooltip>
  </TooltipProvider>
  <span :id="reasonId" class="sr-only">{{ reason }}</span>
</template>
