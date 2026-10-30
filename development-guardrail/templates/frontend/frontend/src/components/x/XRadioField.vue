<script setup lang="ts">
import { computed, inject, provide } from 'vue'
import XRadio from './XRadio.vue'
import {
  X_FORM_KEY,
  X_ITEM_KEY,
  itemText as readText,
  itemValue as readValue,
  useXField,
  useXId,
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
    /** 이 저장소 추가: 항목의 보조 설명 키 */
    itemDescription?: string
    vertical?: boolean
    /** 고른 항목을 다시 누르면 선택을 풉니다. */
    toggle?: boolean
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
  }>(),
  {
    items: () => [],
    itemText: 'text',
    itemValue: 'value',
    itemDescription: 'description',
    vertical: false,
    toggle: false,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
  },
)

const model = defineModel<unknown>()
const emit = defineEmits<{ change: [value: unknown] }>()

const item = inject(X_ITEM_KEY, null)
const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => undefined)
// 같은 name의 네이티브 라디오라 화살표 키 이동은 브라우저가 맡습니다.
const name = useXId('x-radio-group')

// 안쪽 x-radio는 그룹이 대신 검증하므로 폼·라벨에 따로 등록하지 않게 막습니다.
provide(X_FORM_KEY, null as unknown as XFormContext)
provide(X_ITEM_KEY, null as unknown as XItemContext)

const options = computed(() =>
  props.items.map((entry, index) => {
    const record = entry as Record<string, unknown>
    const description = record[props.itemDescription]
    return {
      key: index,
      text: readText(record, props.itemText),
      value: readValue(record, props.itemValue),
      description: description == null || description === '' ? undefined : String(description),
      disabled: record.disabled === true,
    }
  }),
)

function onUpdate(value: unknown) {
  model.value = value
  emit('change', value)
}
</script>

<template>
  <div class="x-field x-radio-field" :class="$attrs.class" :style="$attrs.style as string">
    <div
      :id="inputId"
      v-bind="{ ...$attrs, class: undefined, style: undefined }"
      class="x-radio-field__group"
      :class="{ 'x-radio-field__group--vertical': vertical }"
      role="radiogroup"
      :aria-labelledby="item ? `${inputId}-label` : undefined"
      :aria-invalid="error ? 'true' : undefined"
      :aria-required="essential || undefined"
      :aria-readonly="isReadonly || undefined"
      :aria-describedby="error ? `${inputId}-help` : undefined"
    >
      <XRadio
        v-for="option in options"
        :key="option.key"
        :model-value="model"
        :value="option.value"
        :name="name"
        :text="option.text"
        :description="option.description"
        :toggle="toggle"
        :readonly="isReadonly"
        :disabled="isDisabled || option.disabled"
        :essential="essential"
        :class="{ 'x-radio-field__item--error': error }"
        @update:model-value="onUpdate"
      />
    </div>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-radio-field__group {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  gap: var(--x-spacing-xs) var(--x-spacing-lg);
  min-height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-2xs) 0;
}
.x-radio-field__group--vertical {
  flex-direction: column;
  flex-wrap: nowrap;
  gap: var(--x-spacing-xs);
}
.x-radio-field__item--error .x-radio:not(.x-radio--checked) {
  --x-radio-border: var(--x-color-border-error);
}
</style>
