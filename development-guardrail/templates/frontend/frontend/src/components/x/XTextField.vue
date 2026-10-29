<script setup lang="ts">
import { computed, ref } from 'vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    placeholder?: string
    maxlength?: number
    readonly?: boolean
    disabled?: boolean
    /** 필수 표시(노란 배경). 검증은 rules로 합니다. */
    essential?: boolean
    rules?: XRules
    upperCase?: boolean
    lowerCase?: boolean
    /** 입력할 수 있는 글자: alpha, numeric, alphanumeric 또는 정규식 */
    regex?: 'alpha' | 'numeric' | 'alphanumeric' | RegExp
    borderless?: boolean
    /** 이 저장소 추가: input type */
    type?: 'text' | 'password' | 'email' | 'url' | 'search' | 'tel' | 'number'
    /** 이 저장소 추가: 입력 아래 도움말 */
    helperText?: string
  }>(),
  {
    placeholder: undefined,
    maxlength: undefined,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
    upperCase: false,
    lowerCase: false,
    regex: undefined,
    borderless: false,
    type: 'text',
    helperText: undefined,
  },
)

const model = defineModel<string | number | null | undefined>({ default: '' })
const emit = defineEmits<{ enter: [event: KeyboardEvent]; blur: [event: FocusEvent] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => '')
const input = ref<HTMLInputElement>()

const REGEX: Record<string, RegExp> = {
  alpha: /[^a-zA-Z]/g,
  numeric: /[^0-9]/g,
  alphanumeric: /[^a-zA-Z0-9]/g,
}

function transform(value: string): string {
  let next = value
  if (props.regex) {
    const pattern = typeof props.regex === 'string' ? REGEX[props.regex] : null
    if (pattern) next = next.replace(pattern, '')
    else if (props.regex instanceof RegExp)
      next = [...next].filter((char) => (props.regex as RegExp).test(char)).join('')
  }
  if (props.upperCase) next = next.toUpperCase()
  if (props.lowerCase) next = next.toLowerCase()
  return next
}

function onInput(event: Event) {
  const target = event.target as HTMLInputElement
  const next = transform(target.value)
  if (next !== target.value) target.value = next
  model.value = props.type === 'number' && next !== '' ? Number(next) : next
}

const value = computed(() => (model.value == null ? '' : String(model.value)))

defineExpose({ focus: () => input.value?.focus(), input })
</script>

<template>
  <div class="x-field x-text-field" :class="$attrs.class" :style="$attrs.style as string">
    <div
      class="x-input"
      :class="{
        'x-input--essential': essential && !isReadonly && !isDisabled,
        'x-input--error': error,
        'x-input--readonly': isReadonly,
        'x-input--disabled': isDisabled,
        'x-input--borderless': borderless,
      }"
    >
      <span v-if="$slots.leading" class="x-input__adornment"><slot name="leading" /></span>
      <input
        :id="inputId"
        ref="input"
        class="x-input__control"
        :type="type"
        :value="value"
        :placeholder="placeholder"
        :maxlength="maxlength"
        :readonly="isReadonly"
        :disabled="isDisabled"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="essential || undefined"
        :aria-describedby="error || helperText ? `${inputId}-help` : undefined"
        v-bind="{ ...$attrs, class: undefined, style: undefined }"
        @input="onInput"
        @keydown.enter="emit('enter', $event)"
        @blur="emit('blur', $event)"
      />
      <span v-if="$slots.trailing" class="x-input__adornment"><slot name="trailing" /></span>
    </div>
    <p
      v-if="error || helperText"
      :id="`${inputId}-help`"
      class="x-helper-text"
      :class="{ 'x-helper-text--error': error }"
    >
      {{ error || helperText }}
    </p>
  </div>
</template>
