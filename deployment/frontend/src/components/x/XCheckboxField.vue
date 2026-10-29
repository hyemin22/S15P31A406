<script setup lang="ts">
import { computed, inject, provide } from 'vue'
import XCheckbox from './XCheckbox.vue'
import {
  X_FORM_KEY,
  X_ITEM_KEY,
  itemText as readText,
  itemValue as readValue,
  useXField,
  type XFormContext,
  type XItemContext,
  type XRules,
} from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    items?: readonly object[]
    itemText?: string
    itemValue?: string
    /** 세로로 나열합니다. */
    vertical?: boolean
    shape?: 'basic' | 'circle'
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
  }>(),
  {
    items: () => [],
    itemText: 'text',
    itemValue: 'value',
    vertical: false,
    shape: 'basic',
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
  },
)

const model = defineModel<unknown[]>({ default: () => [] })
const emit = defineEmits<{ change: [value: unknown[]] }>()

const item = inject(X_ITEM_KEY, null)
const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => [])

// 안쪽 x-checkbox는 그룹이 대신 검증하므로 폼·라벨에 따로 등록하지 않게 막습니다.
provide(X_FORM_KEY, null as unknown as XFormContext)
provide(X_ITEM_KEY, null as unknown as XItemContext)

const options = computed(() =>
  props.items.map((entry, index) => {
    const record = entry as Record<string, unknown>
    return {
      key: index,
      text: readText(record, props.itemText),
      value: readValue(record, props.itemValue),
      disabled: record.disabled === true,
    }
  }),
)

function isChecked(value: unknown): boolean {
  return (model.value ?? []).includes(value)
}

function toggle(value: unknown, checked: boolean) {
  const current = model.value ?? []
  const next = checked ? [...current, value] : current.filter((candidate) => candidate !== value)
  // 화면 순서를 지킵니다.
  const ordered = options.value
    .map((option) => option.value)
    .filter((candidate) => next.includes(candidate))
  model.value = ordered
  emit('change', ordered)
}
</script>

<template>
  <div class="x-field x-checkbox-field" :class="$attrs.class" :style="$attrs.style as string">
    <div
      :id="inputId"
      v-bind="{ ...$attrs, class: undefined, style: undefined }"
      class="x-checkbox-field__group"
      :class="{ 'x-checkbox-field__group--vertical': vertical }"
      role="group"
      :aria-labelledby="item ? `${inputId}-label` : undefined"
      :aria-invalid="error ? 'true' : undefined"
      :aria-required="essential || undefined"
      :aria-describedby="error ? `${inputId}-help` : undefined"
    >
      <XCheckbox
        v-for="option in options"
        :key="option.key"
        :model-value="isChecked(option.value)"
        :text="option.text"
        :shape="shape"
        :readonly="isReadonly"
        :disabled="isDisabled || option.disabled"
        :essential="essential"
        :class="{ 'x-checkbox-field__item--error': error }"
        @update:model-value="toggle(option.value, $event === true)"
      />
    </div>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-checkbox-field__group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-lg);
  min-height: var(--x-size-base-sm-md);
}
.x-checkbox-field__group--vertical {
  flex-direction: column;
  flex-wrap: nowrap;
  align-items: flex-start;
  gap: var(--x-spacing-xs);
}
.x-checkbox-field__item--error .x-checkbox {
  --x-checkbox-border: var(--x-color-border-error);
}
</style>
