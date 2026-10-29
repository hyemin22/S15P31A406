<script setup lang="ts">
import { computed, ref } from 'vue'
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
  <form class="selection-form" @submit.prevent="submit">
    <header class="selection-form__header">
      <p class="selection-form__eyebrow">GSCode · 서비스 기획</p>
      <h1 class="selection-form__title">{{ question.title }}</h1>
      <p class="selection-form__explain">{{ question.explain }}</p>
      <p class="selection-form__mode">
        {{ question.multiSelect ? '여러 개를 함께 고를 수 있어요.' : '한 개만 골라 주세요.' }}
      </p>
    </header>

    <fieldset v-if="question.multiSelect" class="selection-form__options" :disabled="busy">
      <legend class="sr-only">여러 개 선택</legend>
      <x-checkbox
        v-for="(option, index) in question.options"
        :id="`option-${index}`"
        :key="option.value"
        class="selection-form__option"
        :class="{ 'selection-form__option--selected': selected.includes(option.value) }"
        :model-value="selected.includes(option.value)"
        :aria-label="option.label"
        @update:model-value="toggle(option.value, $event === true)"
      >
        <span class="selection-form__label">{{ option.label }}</span>
        <span class="selection-form__description">{{ option.description }}</span>
      </x-checkbox>
    </fieldset>

    <div v-else role="radiogroup" aria-label="한 개 선택" class="selection-form__options">
      <x-radio
        v-for="(option, index) in question.options"
        :id="`option-${index}`"
        :key="option.value"
        name="selection-single"
        class="selection-form__option"
        :class="{ 'selection-form__option--selected': selected.includes(option.value) }"
        :value="option.value"
        :model-value="selected[0] ?? ''"
        :aria-label="option.label"
        :disabled="busy"
        @update:model-value="selectOne"
      >
        <span class="selection-form__label">{{ option.label }}</span>
        <span class="selection-form__description">{{ option.description }}</span>
      </x-radio>
    </div>

    <div v-if="question.allowCustom" class="selection-form__custom">
      <label for="custom-answer" class="selection-form__custom-label">목록에 없는 내용</label>
      <x-text-field
        id="custom-answer"
        :model-value="custom"
        :disabled="busy"
        :maxlength="500"
        placeholder="원하는 내용이 있으면 적어 주세요"
        @update:model-value="setCustom($event ?? '')"
      />
    </div>

    <footer class="selection-form__footer">
      <p role="status" class="selection-form__count">{{ selectedCount }}개 선택했어요.</p>
      <x-box auto-layout="row" contents-gap="small">
        <x-button text="취소" :disabled="busy" @click="emit('cancel')" />
        <x-button
          type="submit"
          shape="solid"
          color="primary"
          icon="check"
          :text="busy ? '저장 중' : '선택 완료'"
          :disabled="!canSubmit || busy"
        />
      </x-box>
    </footer>
  </form>
</template>

<style scoped>
.selection-form {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xl);
}
.selection-form__header {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.selection-form__eyebrow {
  color: var(--x-color-fg-primary-bold);
  font-size: 12px;
  font-weight: 700;
  line-height: 18px;
}
.selection-form__title {
  font-size: 20px;
  font-weight: 600;
  line-height: 28px;
}
.selection-form__explain {
  color: var(--x-color-fg-secondary);
}
.selection-form__mode {
  color: var(--x-color-fg-primary);
  font-size: 12px;
  font-weight: 500;
  line-height: 18px;
}
.selection-form__options {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}
/* 항목 카드: x-checkbox·x-radio의 라벨을 카드 전체로 넓혀 어디를 눌러도 고릅니다. */
.selection-form__option {
  display: flex;
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  transition:
    border-color 0.15s,
    background-color 0.15s;
}
.selection-form__option:hover {
  border-color: var(--x-color-border-primary);
}
.selection-form__option--selected {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary-tint);
}
.selection-form__option :deep(.x-checkbox),
.selection-form__option :deep(.x-radio) {
  align-items: flex-start;
  width: 100%;
  padding: var(--x-spacing-md) var(--x-spacing-lg);
}
.selection-form__option :deep(.x-checkbox__input),
.selection-form__option :deep(.x-radio__input) {
  top: var(--x-spacing-md);
  left: var(--x-spacing-lg);
  transform: none;
  margin-top: var(--x-spacing-2xs);
}
.selection-form__option :deep(.x-checkbox__box) {
  margin-top: var(--x-spacing-2xs);
}
.selection-form__option :deep(.x-checkbox__text),
.selection-form__option :deep(.x-radio__text) {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
}
.selection-form__label {
  font-weight: 700;
}
.selection-form__description {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
  line-height: 18px;
}
.selection-form__custom {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.selection-form__custom-label {
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 500;
}
.selection-form__footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-lg);
  padding-top: var(--x-spacing-lg-xl);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.selection-form__count {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
}
</style>
