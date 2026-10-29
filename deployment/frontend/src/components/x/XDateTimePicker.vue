<script setup lang="ts">
import { computed, ref } from 'vue'
import XIconButton from './XIconButton.vue'
import { useXField, type XRules } from './shared'

defineOptions({ inheritAttrs: false })

type PickerType = 'date' | 'datetime' | 'time'
type Parts = Partial<Record<'YYYY' | 'MM' | 'DD' | 'HH' | 'mm' | 'ss', string>>

const props = withDefaults(
  defineProps<{
    type?: PickerType
    /** 화면 표시 형식. 브라우저 날짜 입력을 쓰므로 표시에는 쓰지 않고 받기만 합니다. */
    format?: string
    /** 모델 형식. 기본 date 'YYYYMMDD' · datetime 'YYYYMMDDHHmm' · time 'HHmm' */
    valueFormat?: string
    /** string(기본)이면 valueFormat 문자열, date면 Date 객체를 모델에 넣습니다. */
    dateType?: 'string' | 'date'
    /** 값 지우기 버튼 */
    clearable?: boolean
    /** 오늘 버튼 */
    today?: boolean
    /** 고를 수 있는 처음·끝 값 (valueFormat 문자열) */
    min?: string
    max?: string
    placeholder?: string
    readonly?: boolean
    disabled?: boolean
    essential?: boolean
    rules?: XRules
  }>(),
  {
    type: 'date',
    format: undefined,
    valueFormat: undefined,
    dateType: 'string',
    clearable: false,
    today: false,
    min: undefined,
    max: undefined,
    placeholder: undefined,
    readonly: false,
    disabled: false,
    essential: false,
    rules: undefined,
  },
)

const model = defineModel<string | Date | null | undefined>({ default: '' })
const emit = defineEmits<{ change: [value: string | Date | null] }>()

const { error, isReadonly, isDisabled, inputId } = useXField(props, model, () =>
  props.dateType === 'date' ? null : '',
)
const input = ref<HTMLInputElement>()

const DEFAULT_FORMAT: Record<PickerType, string> = {
  date: 'YYYYMMDD',
  datetime: 'YYYYMMDDHHmm',
  time: 'HHmm',
}
const NATIVE_FORMAT: Record<PickerType, string> = {
  date: 'YYYY-MM-DD',
  datetime: 'YYYY-MM-DDTHH:mm',
  time: 'HH:mm',
}
const NATIVE_TYPE: Record<PickerType, string> = {
  date: 'date',
  datetime: 'datetime-local',
  time: 'time',
}
const TOKEN = /YYYY|MM|DD|HH|mm|ss/g

const valueFormat = computed(() => props.valueFormat ?? DEFAULT_FORMAT[props.type])

/** 형식 문자열대로 값을 쪼갭니다. 맞지 않으면 null */
function parse(value: string, format: string): Parts | null {
  const tokens = format.match(TOKEN) ?? []
  const pattern = format
    .split(TOKEN)
    .map((literal) => literal.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .map((literal, index) =>
      index < tokens.length ? `${literal}(\\d{${tokens[index]!.length}})` : literal,
    )
    .join('')
  const match = new RegExp(`^${pattern}$`).exec(value)
  if (!match) return null
  const parts: Parts = {}
  tokens.forEach((token, index) => {
    parts[token as keyof Parts] = match[index + 1]
  })
  return parts
}

/** 형식에 필요한 조각이 모두 있으면 문자열로 만듭니다. */
function compose(parts: Parts, format: string): string {
  const needed = format.match(TOKEN) ?? []
  if (needed.some((token) => !parts[token as keyof Parts])) return ''
  return format.replace(TOKEN, (token) => parts[token as keyof Parts] ?? '')
}

function fromDate(date: Date): Parts {
  const pad = (value: number) => String(value).padStart(2, '0')
  return {
    YYYY: String(date.getFullYear()).padStart(4, '0'),
    MM: pad(date.getMonth() + 1),
    DD: pad(date.getDate()),
    HH: pad(date.getHours()),
    mm: pad(date.getMinutes()),
    ss: pad(date.getSeconds()),
  }
}

function toDate(parts: Parts): Date {
  const now = new Date()
  return new Date(
    Number(parts.YYYY ?? now.getFullYear()),
    Number(parts.MM ?? 1) - 1,
    Number(parts.DD ?? 1),
    Number(parts.HH ?? 0),
    Number(parts.mm ?? 0),
    Number(parts.ss ?? 0),
  )
}

function modelParts(value: unknown): Parts | null {
  if (value instanceof Date) return Number.isNaN(value.getTime()) ? null : fromDate(value)
  if (typeof value === 'string' && value !== '') return parse(value, valueFormat.value)
  return null
}

function toNative(value: unknown): string {
  const parts = modelParts(value)
  return parts ? compose(parts, NATIVE_FORMAT[props.type]) : ''
}

const nativeValue = computed(() => toNative(model.value))
const nativeMin = computed(() => (props.min ? toNative(props.min) || undefined : undefined))
const nativeMax = computed(() => (props.max ? toNative(props.max) || undefined : undefined))
const editable = computed(() => !isReadonly.value && !isDisabled.value)
const hasValue = computed(() => nativeValue.value !== '')

function commit(parts: Parts | null) {
  let next: string | Date | null
  if (!parts) next = props.dateType === 'date' ? null : ''
  else if (props.dateType === 'date') next = toDate(parts)
  else next = compose(parts, valueFormat.value)
  model.value = next
  emit('change', next)
}

function onInput(event: Event) {
  const value = (event.target as HTMLInputElement).value
  commit(value ? parse(value, NATIVE_FORMAT[props.type]) : null)
}

function setToday() {
  if (!editable.value) return
  const parts = fromDate(new Date())
  if (props.type === 'date') {
    parts.HH = '00'
    parts.mm = '00'
    parts.ss = '00'
  }
  commit(parts)
}

function clear() {
  if (!editable.value) return
  commit(null)
  input.value?.focus()
}

defineExpose({ focus: () => input.value?.focus(), input })
</script>

<template>
  <div class="x-field x-date-time-picker" :class="$attrs.class" :style="$attrs.style as string">
    <div
      class="x-input"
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
        class="x-input__control x-date-time-picker__control"
        :class="{ 'x-date-time-picker__control--empty': !hasValue }"
        :type="NATIVE_TYPE[type]"
        :value="nativeValue"
        :min="nativeMin"
        :max="nativeMax"
        :placeholder="placeholder"
        :readonly="isReadonly"
        :disabled="isDisabled"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="essential || undefined"
        :aria-describedby="error ? `${inputId}-help` : undefined"
        @input="onInput"
      />
      <span
        v-if="(clearable && hasValue && editable) || (today && editable)"
        class="x-input__adornment"
      >
        <XIconButton
          v-if="clearable && hasValue && editable"
          icon="x-close"
          shape="borderless"
          size="xsmall"
          label="지우기"
          @click="clear"
        />
        <button
          v-if="today && editable"
          type="button"
          class="x-date-time-picker__today"
          @click="setToday"
        >
          오늘
        </button>
      </span>
    </div>
    <p v-if="error" :id="`${inputId}-help`" class="x-helper-text x-helper-text--error">
      {{ error }}
    </p>
  </div>
</template>

<style>
.x-date-time-picker__control {
  font-variant-numeric: tabular-nums;
}
.x-date-time-picker__control--empty {
  color: var(--x-color-fg-hint);
}
.x-date-time-picker__control::-webkit-calendar-picker-indicator {
  cursor: pointer;
  opacity: 0.6;
}
.x-input--readonly .x-date-time-picker__control::-webkit-calendar-picker-indicator,
.x-input--disabled .x-date-time-picker__control::-webkit-calendar-picker-indicator {
  display: none;
}
.x-date-time-picker__today {
  flex: none;
  height: var(--x-size-base-xs-sm);
  padding: 0 var(--x-spacing-xs);
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-color-fg-primary);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  cursor: pointer;
}
.x-date-time-picker__today:hover {
  background: var(--x-color-bg-hover);
}
.x-date-time-picker__today:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
</style>
