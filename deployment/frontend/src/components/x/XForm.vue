<script setup lang="ts">
import { computed, nextTick, ref, toRef } from 'vue'
import { provideForm, type XFieldHandle } from './shared'

const props = withDefaults(
  defineProps<{
    /** 열 수 */
    cols?: number
    /** 라벨 폭: tiny 80 · short 120(기본) · medium 160 · long 200 px */
    labelWidth?: 'tiny' | 'short' | 'medium' | 'long'
    /** 안쪽 입력을 모두 readonly로 */
    readonly?: boolean
    /** 안쪽 입력을 모두 disabled로 */
    disabled?: boolean
  }>(),
  { cols: 1, labelWidth: 'short', readonly: false, disabled: false },
)

const emit = defineEmits<{ submit: [event: SubmitEvent] }>()

const LABEL_WIDTH = { tiny: '80px', short: '120px', medium: '160px', long: '200px' } as const

const form = ref<HTMLFormElement>()
const fields = new Set<XFieldHandle>()

provideForm({
  register: (field) => fields.add(field),
  unregister: (field) => fields.delete(field),
  readonly: toRef(props, 'readonly'),
  disabled: toRef(props, 'disabled'),
})

/** 등록된 모든 입력을 검사합니다. 전부 통과하면 true, 아니면 첫 오류 입력으로 포커스를 옮깁니다. */
function validate(): boolean {
  let valid = true
  for (const field of fields) if (!field.validate()) valid = false
  if (!valid)
    void nextTick(() => form.value?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus())
  return valid
}

function resetForm() {
  for (const field of fields) field.reset()
}

function resetValidation() {
  for (const field of fields) field.resetValidation()
}

const style = computed(() => ({
  '--x-form-cols': String(Math.max(1, props.cols)),
  '--x-form-label-width': LABEL_WIDTH[props.labelWidth],
}))

defineExpose({ validate, resetForm, resetValidation })
</script>

<template>
  <form
    ref="form"
    class="x-form"
    :style="style"
    novalidate
    @submit.prevent="emit('submit', $event as SubmitEvent)"
  >
    <slot />
  </form>
</template>

<style>
/* 입력 폼: 위쪽 1.5px primary 테두리, 열마다 라벨 + 입력 */
.x-form {
  display: grid;
  grid-template-columns: repeat(var(--x-form-cols, 1), minmax(0, 1fr));
  min-width: 0;
  border-top: var(--x-border-width-control) solid var(--x-color-border-primary);
}
</style>
