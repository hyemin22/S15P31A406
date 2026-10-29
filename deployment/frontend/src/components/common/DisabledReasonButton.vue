<script setup lang="ts">
import { computed, useId } from 'vue'

const props = defineProps<{
  reason: string
  /** 버튼 크기. 이전 화면이 넘기던 sm·lg 같은 값도 받습니다(sm·xs는 small, 나머지는 medium). */
  size?: 'small' | 'medium' | 'xs' | 'sm' | 'default' | 'lg'
}>()

/**
 * 누를 수 없는 버튼. 이유는 늘 보이는 글자 대신 마우스를 올리거나 키보드로 포커스하면 툴팁(x-tooltip)으로 보여 줍니다.
 * disabled 버튼은 포인터 · 포커스 이벤트를 받지 않아 툴팁이 뜨지 않으므로 aria-disabled로 비활성을 알리고,
 * 화면 낭독기에는 숨긴 이유 글자를 aria-describedby로 늘 연결합니다.
 * 툴팁은 버튼을 감싼 자리에 붙여, 툴팁이 버튼 설명을 한 번 더 더하지 않게 합니다.
 */
const anchorId = useId()
const reasonId = useId()
const buttonSize = computed(() =>
  props.size === 'small' || props.size === 'sm' || props.size === 'xs' ? 'small' : 'medium',
)
</script>

<template>
  <span :id="anchorId" class="disabled-reason-button">
    <x-button
      :size="buttonSize"
      class="x-button--disabled"
      aria-disabled="true"
      :aria-describedby="reasonId"
      @click.prevent
    >
      <slot />
    </x-button>
  </span>
  <x-tooltip :target-id="anchorId" :content="reason" />
  <span :id="reasonId" class="sr-only">{{ reason }}</span>
</template>

<style scoped>
/* 누를 수 없는 border 버튼 모양(x-button disabled)을 쓰되, 툴팁을 보도록 포커스는 받습니다. */
.disabled-reason-button {
  display: inline-flex;
  flex: none;
}
</style>
