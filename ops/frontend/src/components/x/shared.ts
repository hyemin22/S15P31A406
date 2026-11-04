// x- 컴포넌트가 함께 쓰는 타입, 크기 대응표, 입력 검증을 둡니다.
import {
  computed,
  getCurrentInstance,
  inject,
  onBeforeUnmount,
  provide,
  ref,
  watch,
  type InjectionKey,
  type Ref,
} from 'vue'

export type XButtonColor = 'primary' | 'neutral' | 'warning' | 'success' | 'error'
export type XBadgeColor = XButtonColor | 'info' | 'serious' | 'challenge' | 'disabled'
export type XToastColor = 'blue' | 'warning' | 'success' | 'error'
export type XSize = 'xsmall' | 'small' | 'medium' | 'large'
export type XGap =
  | 'none'
  | 'xsmall'
  | 'small'
  | 'medium'
  | 'large'
  | 'xlarge'
  | '2xlarge'
  | '3xlarge'
  | '4xlarge'
  | '5xlarge'
export type XItem = { value: unknown; text: string; disabled?: boolean } & Record<string, unknown>

/**
 * 이 저장소 추가: x-file-uploader · x-file-downloader의 파일 한 줄. [key]로 행을 구분합니다.
 * 새로 고른 파일은 [file]이 있고, 이미 올린 파일은 화면이 정한 [id](서버 ID 등)가 있습니다.
 */
export type XFileItem = { key: string; name: string; size: number; file?: File; id?: number }

/** 이 저장소 추가: 파일 크기를 「0 B」, 「1.5 KB」, 「100 MB」처럼 씁니다(1024 단위, 소수 한 자리). */
export function formatFileSize(bytes: number): string {
  const units = ['B', 'KB', 'MB', 'GB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  const text = unit === 0 ? String(value) : String(Math.round(value * 10) / 10)
  return `${text} ${units[unit]}`
}

/** 크기 prop 값을 간격 변수로 바꿉니다. xsmall 4 · small 8 · medium 12 · large 16 · xlarge 24 */
export const GAP_VAR: Record<XGap, string> = {
  none: 'var(--x-spacing-none)',
  xsmall: 'var(--x-spacing-xs)',
  small: 'var(--x-spacing-sm)',
  medium: 'var(--x-spacing-md)',
  large: 'var(--x-spacing-lg)',
  xlarge: 'var(--x-spacing-xl)',
  '2xlarge': 'var(--x-spacing-2xl)',
  '3xlarge': 'var(--x-spacing-3xl)',
  '4xlarge': 'var(--x-spacing-4xl)',
  '5xlarge': 'var(--x-spacing-5xl)',
}

export function gapValue(gap: XGap | undefined): string | undefined {
  return gap ? GAP_VAR[gap] : undefined
}

let uid = 0
/** 라벨과 입력을 잇는 고유 id */
export function useXId(prefix = 'x'): string {
  uid += 1
  return `${prefix}-${uid}`
}

let closeOpenMenu: (() => void) | null = null
/**
 * 드롭다운 목록은 한 번에 하나만 엽니다. [open]이 켜지면 앞서 열린 다른 목록을 닫습니다.
 * x-dropdown(선택 상자)과 x-multi-dropdown(팝오버)은 바깥 클릭을 다르게 처리해, 서로를 누르면 둘 다 열린 채 남을 때가 있습니다.
 * 다른 목록 때문에 닫힐 때는 포커스를 제 트리거로 돌리지 않습니다. 돌리면 막 열린 목록이 바깥 포커스로 보고 닫힙니다.
 * 반환한 onCloseAutoFocus를 목록 내용의 close-auto-focus에 겁니다.
 */
export function useExclusiveMenu(open: Ref<boolean>) {
  let closedByOther = false
  const close = () => {
    closedByOther = true
    open.value = false
  }
  watch(open, (value) => {
    if (value) {
      closedByOther = false
      if (closeOpenMenu && closeOpenMenu !== close) closeOpenMenu()
      closeOpenMenu = close
    } else if (closeOpenMenu === close) closeOpenMenu = null
  })
  onBeforeUnmount(() => {
    if (closeOpenMenu === close) closeOpenMenu = null
  })
  function onCloseAutoFocus(event: Event) {
    if (closedByOther) event.preventDefault()
    closedByOther = false
  }
  return { onCloseAutoFocus }
}

/** items의 글자·값 키를 item-text / item-value로 바꿀 수 있습니다. */
export function itemText(item: Record<string, unknown>, key = 'text'): string {
  const value = item[key]
  return value == null ? '' : String(value)
}

export function itemValue(item: Record<string, unknown>, key = 'value'): unknown {
  return item[key]
}

// ── 입력 검증 ────────────────────────────────────────────────

export type XRule = (value: unknown) => true | string
export type XRules = string | XRule | XRule[]

export const REQUIRED_MESSAGE = '필수 입력 항목입니다.'

function isEmpty(value: unknown): boolean {
  if (value == null) return true
  if (typeof value === 'string') return value.trim() === ''
  if (Array.isArray(value)) return value.length === 0
  return false
}

/** rules="required" 같은 문자열 규칙과 함수 규칙을 함수 목록으로 바꿉니다. */
export function normalizeRules(rules: XRules | undefined): XRule[] {
  if (!rules) return []
  if (typeof rules === 'function') return [rules]
  if (Array.isArray(rules)) return rules
  return rules
    .split('|')
    .map((name) => name.trim())
    .filter(Boolean)
    .map((name): XRule => {
      if (name === 'required') return (value) => (isEmpty(value) ? REQUIRED_MESSAGE : true)
      return () => true
    })
}

export interface XFieldHandle {
  validate: () => boolean
  reset: () => void
  resetValidation: () => void
}

export interface XFormContext {
  register: (field: XFieldHandle) => void
  unregister: (field: XFieldHandle) => void
  readonly: Ref<boolean>
  disabled: Ref<boolean>
}

export const X_FORM_KEY: InjectionKey<XFormContext> = Symbol('x-form')

/** x-form-item·x-filter-item이 라벨과 입력을 잇고, 입력이 필수 표시를 알리는 통로 */
export interface XItemContext {
  inputId: string
  setRequired: (required: boolean) => void
}

export const X_ITEM_KEY: InjectionKey<XItemContext> = Symbol('x-form-item')

const claimedItems = new WeakSet<XItemContext>()

export function provideForm(context: XFormContext) {
  provide(X_FORM_KEY, context)
}

interface FieldProps {
  rules?: XRules
  readonly?: boolean
  disabled?: boolean
  essential?: boolean
}

/**
 * 입력 컴포넌트의 공통 동작: 감싸는 x-form에 등록하고, rules로 검증하고, 오류 문구를 돌려줍니다.
 * 값이 바뀌면 이미 보인 오류를 다시 검사합니다.
 */
export function useXField<T>(props: FieldProps, model: Ref<T>, emptyValue: () => T) {
  const form = inject(X_FORM_KEY, null)
  const item = inject(X_ITEM_KEY, null)
  const error = ref<string | null>(null)
  const touched = ref(false)
  const initial = model.value
  const rules = computed(() => normalizeRules(props.rules))
  const isReadonly = computed(() => props.readonly || form?.readonly.value === true)
  const isDisabled = computed(() => props.disabled || form?.disabled.value === true)
  // 한 칸에 입력이 여럿이면(기간 picker 두 개 등) 첫 입력만 라벨과 잇고 나머지는 새 id를 받습니다.
  const linked = !!item && !claimedItems.has(item)
  if (item) claimedItems.add(item)
  const inputId = linked ? item.inputId : useXId('x-input')

  function validate(): boolean {
    touched.value = true
    for (const rule of rules.value) {
      const result = rule(model.value)
      if (result !== true) {
        error.value = result
        return false
      }
    }
    error.value = null
    return true
  }

  function resetValidation() {
    touched.value = false
    error.value = null
  }

  function reset() {
    model.value = initial ?? emptyValue()
    resetValidation()
  }

  watch(model, () => {
    if (touched.value) validate()
  })

  const handle: XFieldHandle = { validate, reset, resetValidation }
  form?.register(handle)
  if (getCurrentInstance())
    onBeforeUnmount(() => {
      form?.unregister(handle)
      if (linked) claimedItems.delete(item)
    })
  if (linked)
    item.setRequired(typeof props.rules === 'string' && props.rules.split('|').includes('required'))

  return { error, isReadonly, isDisabled, inputId, validate, reset, resetValidation }
}
