<script setup lang="ts">
import { computed, ref } from 'vue'
import XIconButton from './XIconButton.vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    placeholder?: string
    maxlength?: number
    /** 오른쪽 검색 아이콘 (ICONS.md 이름) */
    icon?: string
    readonly?: boolean
    /** readonly여도 검색 버튼은 누를 수 있게 합니다. */
    enableSearch?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
    /** 검색 버튼 이름 */
    searchLabel?: string
  }>(),
  {
    placeholder: undefined,
    maxlength: undefined,
    icon: 'search-md',
    readonly: false,
    enableSearch: false,
    disabled: false,
    essential: false,
    rules: undefined,
    searchLabel: '검색',
  },
)

const model = defineModel<string | null | undefined>({ default: '' })
const emit = defineEmits<{ search: [value: string]; blur: [event: FocusEvent] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => '')
const input = ref<HTMLInputElement>()

const value = computed(() => model.value ?? '')
const searchDisabled = computed(() => isDisabled.value || (isReadonly.value && !props.enableSearch))

function onInput(event: Event) {
  model.value = (event.target as HTMLInputElement).value
}

function search() {
  if (searchDisabled.value) return
  emit('search', value.value)
}

function onEnter(event: KeyboardEvent) {
  // 한글 조합 중 Enter는 조합 완료로만 씁니다.
  if (event.isComposing) return
  event.preventDefault()
  search()
}

defineExpose({ focus: () => input.value?.focus(), input })
</script>

<template>
  <div class="x-field x-search-field" :class="$attrs.class" :style="$attrs.style as string">
    <div
      class="x-input x-search-field__box"
      :class="{
        'x-input--essential': essential && !isReadonly && !isDisabled,
        'x-input--error': error,
        'x-input--readonly': isReadonly,
        'x-input--disabled': isDisabled,
      }"
    >
      <input
        :id="inputId"
        ref="input"
        v-bind="{ ...$attrs, class: undefined, style: undefined }"
        class="x-input__control"
        type="search"
        :value="value"
        :placeholder="placeholder"
        :maxlength="maxlength"
        :readonly="isReadonly"
        :disabled="isDisabled"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="essential || undefined"
        :aria-describedby="error ? `${inputId}-help` : undefined"
        @input="onInput"
        @keydown.enter="onEnter"
        @blur="emit('blur', $event)"
      />
      <XIconButton
        class="x-search-field__button"
        :icon="icon"
        shape="borderless"
        size="xsmall"
        :label="searchLabel"
        :disabled="searchDisabled"
        @click="search"
      />
    </div>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-search-field__box {
  padding-right: var(--x-spacing-xs);
}
.x-search-field .x-input__control::-webkit-search-cancel-button {
  display: none;
}
</style>
