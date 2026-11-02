<script setup lang="ts">
import { computed, inject, provide, ref } from 'vue'
import { PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import XButton from './XButton.vue'
import XCheckbox from './XCheckbox.vue'
import XIcon from './XIcon.vue'
import {
  X_FORM_KEY,
  X_ITEM_KEY,
  itemText as readText,
  itemValue as readValue,
  useExclusiveMenu,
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
    placeholder?: string
    /** 맨 위에 "전체 선택" 항목을 둡니다. */
    selectAll?: boolean
    msgSelectAll?: string
    /** 적용 버튼을 눌러야 모델에 반영합니다. */
    applyBtn?: boolean
    msgApply?: string
    /** 이 개수보다 많이 고르면 "N개 선택"으로 줄여 보입니다. */
    maxDisplay?: number
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
    msgNoData?: string
  }>(),
  {
    items: () => [],
    itemText: 'text',
    itemValue: 'value',
    placeholder: '선택',
    selectAll: false,
    msgSelectAll: '전체 선택',
    applyBtn: false,
    msgApply: '적용',
    maxDisplay: 3,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
    msgNoData: '항목이 없습니다.',
  },
)

const model = defineModel<unknown[]>({ default: () => [] })
const emit = defineEmits<{ change: [value: unknown[]] }>()

const item = inject(X_ITEM_KEY, null)
const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => [])

// 목록 안 x-checkbox는 이 컴포넌트가 대신 검증하므로 폼·라벨에 따로 등록하지 않게 막습니다.
provide(X_FORM_KEY, null as unknown as XFormContext)
provide(X_ITEM_KEY, null as unknown as XItemContext)

const open = ref(false)
const menu = useExclusiveMenu(open)
const draft = ref<unknown[]>([])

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

/** 적용 버튼이 있으면 열려 있는 동안 고친 값, 없으면 모델 */
const working = computed(() => (props.applyBtn ? draft.value : (model.value ?? [])))
const selectable = computed(() => options.value.filter((option) => !option.disabled))
const allChecked = computed(
  () =>
    selectable.value.length > 0 &&
    selectable.value.every((option) => working.value.includes(option.value)),
)
const someChecked = computed(
  () =>
    !allChecked.value && selectable.value.some((option) => working.value.includes(option.value)),
)

const selectedTexts = computed(() =>
  options.value
    .filter((option) => (model.value ?? []).includes(option.value))
    .map((option) => option.text),
)
const display = computed(() => {
  const count = selectedTexts.value.length
  if (count === 0) return ''
  if (count > props.maxDisplay) return `${count}개 선택`
  return selectedTexts.value.join(', ')
})

function ordered(values: unknown[]): unknown[] {
  return options.value.map((option) => option.value).filter((value) => values.includes(value))
}

function write(values: unknown[]) {
  if (props.applyBtn) {
    draft.value = ordered(values)
    return
  }
  const next = ordered(values)
  model.value = next
  emit('change', next)
}

function toggle(value: unknown, checked: boolean) {
  const current = working.value
  write(checked ? [...current, value] : current.filter((candidate) => candidate !== value))
}

function toggleAll(checked: boolean) {
  const locked = working.value.filter((value) =>
    options.value.some((option) => option.disabled && option.value === value),
  )
  write(checked ? [...locked, ...selectable.value.map((option) => option.value)] : locked)
}

function apply() {
  const next = ordered(draft.value)
  model.value = next
  emit('change', next)
  open.value = false
}

function onOpenChange(value: boolean) {
  if (value && (isReadonly.value || isDisabled.value)) return
  if (value) draft.value = [...(model.value ?? [])]
  open.value = value
}
</script>

<template>
  <div class="x-field x-multi-dropdown" :class="$attrs.class" :style="$attrs.style as string">
    <PopoverRoot :open="open" @update:open="onOpenChange">
      <PopoverTrigger as-child>
        <button
          :id="inputId"
          v-bind="{ ...$attrs, class: undefined, style: undefined }"
          type="button"
          class="x-input x-multi-dropdown__trigger"
          :class="{
            'x-input--essential': essential && !isReadonly && !isDisabled,
            'x-input--error': error,
            'x-input--readonly': isReadonly,
            'x-input--disabled': isDisabled,
            'x-multi-dropdown__trigger--open': open,
          }"
          :disabled="isDisabled"
          :aria-invalid="error ? 'true' : undefined"
          :aria-required="essential || undefined"
          :aria-readonly="isReadonly || undefined"
          :aria-describedby="error ? `${inputId}-help` : undefined"
        >
          <span v-if="display" class="x-multi-dropdown__value" :title="selectedTexts.join(', ')">{{
            display
          }}</span>
          <span v-else class="x-multi-dropdown__value x-multi-dropdown__placeholder">{{
            placeholder
          }}</span>
          <XIcon class="x-multi-dropdown__chevron" icon="chevron-down" size="sm" />
        </button>
      </PopoverTrigger>
      <PopoverPortal>
        <PopoverContent
          class="x-multi-dropdown__menu"
          align="start"
          :side-offset="4"
          @close-auto-focus="menu.onCloseAutoFocus"
        >
          <div
            class="x-multi-dropdown__list"
            role="group"
            :aria-labelledby="item ? `${inputId}-label` : inputId"
          >
            <XCheckbox
              v-if="selectAll && options.length"
              class="x-multi-dropdown__item x-multi-dropdown__item--all"
              :model-value="allChecked"
              :indeterminate="someChecked"
              :text="msgSelectAll"
              @update:model-value="toggleAll($event === true)"
            />
            <XCheckbox
              v-for="option in options"
              :key="option.key"
              class="x-multi-dropdown__item"
              :model-value="working.includes(option.value)"
              :text="option.text"
              :disabled="option.disabled"
              @update:model-value="toggle(option.value, $event === true)"
            />
            <div v-if="!options.length" class="x-multi-dropdown__empty">{{ msgNoData }}</div>
          </div>
          <div v-if="applyBtn" class="x-multi-dropdown__footer">
            <XButton shape="solid" color="primary" size="small" :text="msgApply" @click="apply" />
          </div>
        </PopoverContent>
      </PopoverPortal>
    </PopoverRoot>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-multi-dropdown__trigger {
  border: 0;
  font-size: 13px;
  line-height: 20px;
  text-align: left;
  cursor: pointer;
}
.x-multi-dropdown__trigger.x-input--readonly {
  cursor: default;
}
.x-multi-dropdown__trigger--open {
  --x-input-ring: var(--x-color-border-primary);
}
.x-multi-dropdown__value {
  flex: 1 1 0%;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.x-multi-dropdown__placeholder {
  color: var(--x-color-fg-hint);
}
.x-multi-dropdown__chevron {
  color: var(--x-color-fg-neutral);
  transition: transform 0.15s;
}
.x-multi-dropdown__trigger--open .x-multi-dropdown__chevron {
  transform: rotate(180deg);
}
.x-input--readonly .x-multi-dropdown__chevron,
.x-input--disabled .x-multi-dropdown__chevron {
  color: var(--x-color-fg-neutral-disabled);
}

/* 열린 목록: x-dropdown 목록과 같은 모양 */
.x-multi-dropdown__menu {
  z-index: 60;
  display: flex;
  flex-direction: column;
  min-width: var(--reka-popover-trigger-width);
  max-height: min(320px, var(--reka-popover-content-available-height, 320px));
  padding: var(--x-spacing-xs);
  border: var(--x-border-width-control) solid var(--x-color-border-primary);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  outline: none;
}
.x-multi-dropdown__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-height: 0;
  overflow-y: auto;
}
.x-multi-dropdown__item {
  display: flex;
}
.x-multi-dropdown__item .x-checkbox {
  width: 100%;
  min-height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-xs) 6px;
  border-radius: var(--x-radius-sm);
}
.x-multi-dropdown__item .x-checkbox__input {
  left: 6px;
}
.x-multi-dropdown__item .x-checkbox:hover {
  background: var(--x-color-bg-hover);
}
.x-multi-dropdown__item .x-checkbox--checked {
  background: var(--x-color-bg-selected);
}
.x-multi-dropdown__item--all {
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  padding-bottom: var(--x-spacing-2xs);
}
.x-multi-dropdown__empty {
  padding: var(--x-spacing-xs) 6px;
  color: var(--x-color-fg-hint);
  font-size: 13px;
}
.x-multi-dropdown__footer {
  display: flex;
  flex: none;
  justify-content: flex-end;
  padding-top: var(--x-spacing-xs);
  margin-top: var(--x-spacing-xs);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
</style>
