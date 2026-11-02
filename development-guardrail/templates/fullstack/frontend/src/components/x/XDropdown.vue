<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  SelectContent,
  SelectItem,
  SelectItemText,
  SelectPortal,
  SelectRoot,
  SelectTrigger,
  SelectValue,
  SelectViewport,
} from 'reka-ui'
import XIcon from './XIcon.vue'
import {
  itemText as readText,
  itemValue as readValue,
  useExclusiveMenu,
  useXField,
  type XRules,
} from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    items?: readonly object[]
    itemText?: string
    itemValue?: string
    placeholder?: string
    /** 맨 위에 "선택 없음" 항목을 둡니다. 고르면 값이 undefined가 됩니다. */
    noSelect?: boolean
    msgNoSelect?: string
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
    /** 목록이 비었을 때 문구 */
    msgNoData?: string
  }>(),
  {
    items: () => [],
    itemText: 'text',
    itemValue: 'value',
    placeholder: '선택',
    noSelect: false,
    msgNoSelect: '선택 없음',
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
    msgNoData: '항목이 없습니다.',
  },
)

const model = defineModel<unknown>()
const emit = defineEmits<{ change: [value: unknown] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => undefined)

// reka-ui Select는 빈 문자열 값을 받지 않아 항목 순번을 내부 값으로 쓰고, "선택 없음"은 센티널로 둡니다.
const NO_SELECT = '__x_no_select__'
const open = ref(false)
const menu = useExclusiveMenu(open)

const options = computed(() =>
  props.items.map((item, index) => {
    const record = item as Record<string, unknown>
    return {
      key: String(index),
      text: readText(record, props.itemText),
      value: readValue(record, props.itemValue),
      disabled: record.disabled === true,
    }
  }),
)

const selected = computed(() =>
  model.value == null ? undefined : options.value.find((option) => option.value === model.value),
)

function onSelect(key: unknown) {
  let next: unknown
  if (key !== NO_SELECT) {
    const option = options.value.find((candidate) => candidate.key === key)
    if (!option) return
    next = option.value
  }
  model.value = next
  emit('change', next)
}

function onOpenChange(value: boolean) {
  if (value && isReadonly.value) return
  open.value = value
}
</script>

<template>
  <div class="x-field x-dropdown" :class="$attrs.class" :style="$attrs.style as string">
    <SelectRoot
      :model-value="selected?.key"
      :open="open"
      :disabled="isDisabled"
      @update:model-value="onSelect"
      @update:open="onOpenChange"
    >
      <SelectTrigger
        :id="inputId"
        v-bind="{ ...$attrs, class: undefined, style: undefined }"
        class="x-input x-dropdown__trigger"
        :class="{
          'x-input--essential': essential && !isReadonly && !isDisabled,
          'x-input--error': error,
          'x-input--readonly': isReadonly,
          'x-input--disabled': isDisabled,
          'x-dropdown__trigger--open': open,
        }"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="essential || undefined"
        :aria-readonly="isReadonly || undefined"
        :aria-describedby="error ? `${inputId}-help` : undefined"
      >
        <SelectValue as="span" class="x-dropdown__value">
          <span v-if="selected" class="x-dropdown__text">{{ selected.text }}</span>
          <span v-else class="x-dropdown__placeholder">{{ placeholder }}</span>
        </SelectValue>
        <XIcon class="x-dropdown__chevron" icon="chevron-down" size="sm" />
      </SelectTrigger>
      <SelectPortal>
        <SelectContent
          class="x-menu x-dropdown__menu"
          position="popper"
          :side-offset="4"
          @close-auto-focus="menu.onCloseAutoFocus"
        >
          <SelectViewport class="x-menu__viewport">
            <SelectItem v-if="noSelect" :value="NO_SELECT" class="x-menu__item">
              <SelectItemText>{{ msgNoSelect }}</SelectItemText>
            </SelectItem>
            <SelectItem
              v-for="option in options"
              :key="option.key"
              :value="option.key"
              :disabled="option.disabled"
              :text-value="option.text"
              class="x-menu__item"
            >
              <SelectItemText>{{ option.text }}</SelectItemText>
            </SelectItem>
            <div v-if="!options.length && !noSelect" class="x-menu__empty">{{ msgNoData }}</div>
          </SelectViewport>
        </SelectContent>
      </SelectPortal>
    </SelectRoot>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-dropdown__trigger {
  border: 0;
  font-size: 13px;
  line-height: 20px;
  text-align: left;
  cursor: pointer;
}
.x-dropdown__trigger.x-input--readonly {
  cursor: default;
}
.x-dropdown__trigger.x-input--disabled {
  cursor: not-allowed;
}
.x-dropdown__trigger--open {
  --x-input-ring: var(--x-color-border-primary);
}
.x-dropdown__value {
  flex: 1 1 0%;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.x-dropdown__placeholder {
  color: var(--x-color-fg-hint);
}
.x-dropdown__chevron {
  color: var(--x-color-fg-neutral);
  transition: transform 0.15s;
}
.x-dropdown__trigger--open .x-dropdown__chevron {
  transform: rotate(180deg);
}
.x-input--readonly .x-dropdown__chevron,
.x-input--disabled .x-dropdown__chevron {
  color: var(--x-color-fg-neutral-disabled);
}

/* 열린 목록 (x-menu): 흰 배경, radius 4px, 1.5px primary 테두리, 항목 padding 4px 6px */
.x-menu {
  z-index: 60;
  display: flex;
  flex-direction: column;
  min-width: var(--reka-select-trigger-width, var(--reka-popover-trigger-width, 0));
  max-height: min(280px, var(--reka-select-content-available-height, 280px));
  padding: var(--x-spacing-xs);
  border: var(--x-border-width-control) solid var(--x-color-border-primary);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  overflow: hidden;
}
.x-menu__viewport {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  overflow-y: auto;
}
.x-menu__item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-xs) 6px;
  border-radius: var(--x-radius-sm);
  outline: none;
  cursor: pointer;
  user-select: none;
}
.x-menu__item[data-highlighted],
.x-menu__item:hover {
  background: var(--x-color-bg-hover);
}
.x-menu__item[data-state='checked'],
.x-menu__item[aria-selected='true'] {
  background: var(--x-color-bg-selected);
  color: var(--x-color-fg-primary-bold);
}
.x-menu__item[data-disabled] {
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-menu__empty {
  padding: var(--x-spacing-xs) 6px;
  color: var(--x-color-fg-hint);
}
</style>
