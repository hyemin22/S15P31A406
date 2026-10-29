<script setup lang="ts">
import { computed, ref } from 'vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    placeholder?: string
    rows?: number
    /** 글자 수 표시 */
    counter?: boolean
    maxlength?: number
    /** UTF-8 바이트 수 제한. 넘는 입력은 잘라 냅니다. */
    maxByte?: number
    /** 바이트 수 표시 */
    byteCounter?: boolean
    readonly?: boolean
    disabled?: boolean
    /** 필수 표시(노란 배경). 검증은 rules로 합니다. */
    essential?: boolean
    rules?: XRules
    /** 이 저장소 추가: 입력 아래 도움말 */
    helperText?: string
  }>(),
  {
    placeholder: undefined,
    rows: 3,
    counter: false,
    maxlength: undefined,
    maxByte: undefined,
    byteCounter: false,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
    helperText: undefined,
  },
)

const model = defineModel<string | null | undefined>({ default: '' })
const emit = defineEmits<{ blur: [event: FocusEvent] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () => '')
const textarea = ref<HTMLTextAreaElement>()
const encoder = new TextEncoder()

function byteLength(text: string): number {
  return encoder.encode(text).length
}

/** 바이트 제한을 넘지 않도록 글자 단위로 자릅니다. */
function cutToBytes(text: string, limit: number): string {
  let size = 0
  let result = ''
  for (const char of text) {
    size += byteLength(char)
    if (size > limit) break
    result += char
  }
  return result
}

function onInput(event: Event) {
  const target = event.target as HTMLTextAreaElement
  let next = target.value
  if (props.maxByte != null && byteLength(next) > props.maxByte)
    next = cutToBytes(next, props.maxByte)
  if (next !== target.value) target.value = next
  model.value = next
}

const value = computed(() => model.value ?? '')
const charCount = computed(() => [...value.value].length)
const byteCount = computed(() => byteLength(value.value))
const hasFooter = computed(
  () => !!error.value || !!props.helperText || props.counter || props.byteCounter,
)

defineExpose({ focus: () => textarea.value?.focus(), textarea })
</script>

<template>
  <div class="x-field x-text-area" :class="$attrs.class" :style="$attrs.style as string">
    <div
      class="x-input x-input--multiline"
      :class="{
        'x-input--essential': essential && !isReadonly && !isDisabled,
        'x-input--error': error,
        'x-input--readonly': isReadonly,
        'x-input--disabled': isDisabled,
      }"
    >
      <textarea
        :id="inputId"
        ref="textarea"
        class="x-input__control"
        :rows="rows"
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
        @blur="emit('blur', $event)"
      />
    </div>
    <div v-if="hasFooter" class="x-field__footer">
      <p
        v-if="error || helperText"
        :id="`${inputId}-help`"
        class="x-helper-text"
        :class="{ 'x-helper-text--error': error }"
      >
        {{ error || helperText }}
      </p>
      <p
        v-if="counter || byteCounter"
        class="x-helper-text x-helper-text--counter x-text-area__counter"
      >
        <span v-if="counter"
          >{{ charCount }}<template v-if="maxlength != null"> / {{ maxlength }}</template></span
        >
        <span v-if="byteCounter"
          >{{ byteCount }}<template v-if="maxByte != null"> / {{ maxByte }}</template> byte</span
        >
      </p>
    </div>
  </div>
</template>

<style>
.x-text-area .x-input__control {
  padding: var(--x-spacing-2xs) 0;
}
.x-text-area__counter {
  display: inline-flex;
  gap: var(--x-spacing-sm);
  font-variant-numeric: tabular-nums;
}
</style>
