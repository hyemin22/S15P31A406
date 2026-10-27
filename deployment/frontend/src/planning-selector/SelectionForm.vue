<script setup lang="ts">
import { computed, ref } from 'vue'
import { CheckIcon } from '@lucide/vue'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import type { SelectionAnswer, SelectionQuestion } from './types'

const props = defineProps<{ question: SelectionQuestion; busy?: boolean }>()
const emit = defineEmits<{ submit: [answer: SelectionAnswer]; cancel: [] }>()
const selected = ref([...props.question.selected])
const custom = ref(props.question.custom)
const canSubmit = computed(() => selected.value.length > 0 || custom.value.trim().length > 0)
const selectedCount = computed(() => selected.value.length + (custom.value.trim() ? 1 : 0))

function toggle(value: string, checked: boolean) {
  if (!checked) selected.value = selected.value.filter((v) => v !== value)
  else if (props.question.exclusive.includes(value)) {
    selected.value = [value]
    custom.value = ''
  } else {
    selected.value = [...selected.value.filter((v) => !props.question.exclusive.includes(v)), value]
  }
}
function selectOne(value: unknown) {
  if (typeof value !== 'string') return
  selected.value = [value]
  custom.value = ''
}
function setCustom(value: string | number) {
  custom.value = String(value)
  if (!custom.value.trim()) return
  selected.value = props.question.multiSelect
    ? selected.value.filter((v) => !props.question.exclusive.includes(v))
    : []
}
function submit() {
  if (!canSubmit.value || props.busy) return
  emit('submit', {
    selected: props.question.options
      .filter((o) => selected.value.includes(o.value))
      .map((o) => o.value),
    custom: custom.value,
  })
}
</script>

<template>
  <form class="space-y-6" @submit.prevent="submit">
    <header class="space-y-3">
      <p class="text-caption font-bold text-brand-foreground">GSCode · 서비스 기획</p>
      <h1 class="text-2xl font-bold tracking-tight">{{ question.title }}</h1>
      <p class="text-muted-foreground">{{ question.explain }}</p>
      <p class="text-caption font-medium text-primary">
        {{ question.multiSelect ? '여러 개를 함께 고를 수 있어요.' : '한 개만 골라 주세요.' }}
      </p>
    </header>

    <fieldset v-if="question.multiSelect" class="space-y-3" :disabled="busy">
      <legend class="sr-only">여러 개 선택</legend>
      <label
        v-for="(option, index) in question.options"
        :key="option.value"
        :for="`option-${index}`"
        class="flex cursor-pointer items-start gap-4 rounded-xl border p-4 transition-colors"
        :class="selected.includes(option.value) ? 'border-primary bg-primary/5' : 'bg-card'"
      >
        <Checkbox
          :id="`option-${index}`"
          class="mt-1 size-5"
          :model-value="selected.includes(option.value)"
          :aria-label="option.label"
          @update:model-value="toggle(option.value, $event === true)"
        />
        <span class="flex-1 space-y-1">
          <span class="block font-bold">{{ option.label }}</span>
          <span class="block text-caption text-muted-foreground">{{ option.description }}</span>
        </span>
      </label>
    </fieldset>

    <RadioGroup
      v-else
      :model-value="selected[0] ?? ''"
      :disabled="busy"
      aria-label="한 개 선택"
      class="space-y-3"
      @update:model-value="selectOne"
    >
      <label
        v-for="(option, index) in question.options"
        :key="option.value"
        :for="`option-${index}`"
        class="flex cursor-pointer items-start gap-4 rounded-xl border p-4"
        :class="selected.includes(option.value) ? 'border-primary bg-primary/5' : 'bg-card'"
      >
        <RadioGroupItem
          :id="`option-${index}`"
          :value="option.value"
          class="mt-1"
          :aria-label="option.label"
        />
        <span class="flex-1 space-y-1">
          <span class="block font-bold">{{ option.label }}</span>
          <span class="block text-caption text-muted-foreground">{{ option.description }}</span>
        </span>
      </label>
    </RadioGroup>

    <div v-if="question.allowCustom" class="space-y-2">
      <label for="custom-answer" class="text-caption font-bold">목록에 없는 내용</label>
      <Input
        id="custom-answer"
        :model-value="custom"
        :disabled="busy"
        maxlength="500"
        placeholder="원하는 내용이 있으면 적어 주세요"
        @update:model-value="setCustom"
      />
    </div>

    <footer class="flex flex-wrap items-center justify-between gap-4 border-t pt-5">
      <p role="status" class="text-caption text-muted-foreground">
        {{ selectedCount }}개 선택했어요.
      </p>
      <div class="flex gap-2">
        <Button type="button" variant="outline" :disabled="busy" @click="emit('cancel')"
          >취소</Button
        >
        <Button type="submit" :disabled="!canSubmit || busy"
          ><CheckIcon aria-hidden="true" />{{ busy ? '저장 중' : '선택 완료' }}</Button
        >
      </div>
    </footer>
  </form>
</template>
