<script lang="ts">
import type { ComputedRef, InjectionKey, Ref } from 'vue'

/** x-filter-item이 자기 자리(DOM 순서·span)를 알려 접힘 상태에서 숨을지 묻는 통로 */
export interface XFilterEntry {
  el: Ref<HTMLElement | undefined>
  span: ComputedRef<number>
}
export interface XFilterBoxContext {
  register: (entry: XFilterEntry) => void
  unregister: (entry: XFilterEntry) => void
  isHidden: (entry: XFilterEntry) => boolean
}
export const X_FILTER_BOX_KEY: InjectionKey<XFilterBoxContext> = Symbol('x-filter-box')
</script>

<script setup lang="ts">
import { computed, provide, ref, shallowReactive, toRef } from 'vue'
import XButton from './XButton.vue'
import XIconButton from './XIconButton.vue'
import { provideForm, useXId, type XFieldHandle } from './shared'

const props = withDefaults(
  defineProps<{
    /** 한 줄에 놓을 조건 수 */
    cols?: number
    /** 항목 수와 관계없이 "상세" 접기/펼치기 버튼을 둡니다. */
    collapsible?: boolean
    /** x-page-contents·카드 안에서 배경을 투명하게 */
    transparent?: boolean
    /** radius 8px·상하 padding 15px 카드 모양 */
    card?: boolean
    /** 이 저장소 추가: 버튼 문구·표시 */
    searchText?: string
    resetText?: string
    hideReset?: boolean
    hideSearch?: boolean
    disabled?: boolean
  }>(),
  {
    cols: 3,
    collapsible: false,
    transparent: false,
    card: true,
    searchText: '조회',
    resetText: '초기화',
    hideReset: false,
    hideSearch: false,
    disabled: false,
  },
)

const expanded = defineModel<boolean>('expanded', { default: false })
const emit = defineEmits<{ search: []; reset: [] }>()

const itemsId = useXId('x-filter-box')
const fields = new Set<XFieldHandle>()
const entries = shallowReactive<XFilterEntry[]>([])

provideForm({
  register: (field) => fields.add(field),
  unregister: (field) => fields.delete(field),
  readonly: ref(false),
  disabled: toRef(props, 'disabled'),
})

/** DOM 순서로 줄 세운 뒤 첫 줄(cols 칸)을 넘는 항목 */
const overflowed = computed(() => {
  const ordered = entries
    .filter((entry) => entry.el.value)
    .sort((a, b) =>
      a.el.value!.compareDocumentPosition(b.el.value!) & Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1,
    )
  const hidden = new Set<XFilterEntry>()
  let used = 0
  for (const entry of ordered) {
    used += Math.min(Math.max(1, entry.span.value), props.cols)
    if (used > props.cols) hidden.add(entry)
  }
  return hidden
})

const toggleVisible = computed(() => props.collapsible || overflowed.value.size > 0)

provide(X_FILTER_BOX_KEY, {
  register: (entry) => entries.push(entry),
  unregister: (entry) => {
    const index = entries.indexOf(entry)
    if (index >= 0) entries.splice(index, 1)
  },
  isHidden: (entry) => !expanded.value && overflowed.value.has(entry),
})

/** 등록된 조건을 모두 검사합니다. 숨은 조건에 오류가 있으면 펼칩니다. */
function validate(): boolean {
  let valid = true
  for (const field of fields) if (!field.validate()) valid = false
  if (!valid && overflowed.value.size > 0) expanded.value = true
  return valid
}

/** 조건을 처음 값으로 되돌립니다. */
function reset() {
  for (const field of fields) field.reset()
}

function onSubmit() {
  if (props.disabled || props.hideSearch) return
  if (!validate()) return
  emit('search')
}

function onReset() {
  reset()
  emit('reset')
}

defineExpose({ validate, reset })
</script>

<template>
  <form
    class="x-filter-box"
    :class="{
      'x-filter-box--card': card,
      'x-filter-box--transparent': transparent,
    }"
    role="search"
    novalidate
    @submit.prevent="onSubmit"
  >
    <div :id="itemsId" class="x-filter-box__items" :style="{ '--x-filter-box-cols': String(cols) }">
      <slot />
    </div>
    <div class="x-filter-box__actions">
      <XButton
        v-if="toggleVisible"
        text="상세"
        rounded
        :trailing-icon="expanded ? 'chevron-up' : 'chevron-down'"
        :aria-expanded="expanded ? 'true' : 'false'"
        :aria-controls="itemsId"
        @click="expanded = !expanded"
      />
      <XIconButton
        v-if="!hideReset"
        icon="refresh-ccw-01"
        shape="border"
        :label="resetText"
        :disabled="disabled"
        @click="onReset"
      />
      <XButton
        v-if="!hideSearch"
        type="submit"
        shape="solid"
        color="primary"
        :text="searchText"
        :disabled="disabled"
      />
      <slot name="actions" />
    </div>
  </form>
</template>

<style>
/* 조회 영역: 한 줄에 라벨+입력 3쌍, 오른쪽 끝에 초기화·조회 */
.x-filter-box {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-lg-xl);
  min-width: 0;
  background: var(--x-color-bg-primary-tint);
}
.x-filter-box--card {
  padding: 15px var(--x-spacing-lg-xl) 15px 0;
  border-radius: var(--x-radius-lg);
}
.x-filter-box--transparent {
  background: transparent;
}
.x-filter-box__items {
  display: grid;
  flex: 1 1 0%;
  grid-template-columns: repeat(var(--x-filter-box-cols, 3), minmax(0, 1fr));
  gap: var(--x-spacing-sm) 0;
  min-width: 0;
}
.x-filter-box__actions {
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-sm);
}
@media (max-width: 767px) {
  .x-filter-box {
    flex-direction: column;
    align-items: stretch;
  }
  .x-filter-box__items {
    grid-template-columns: minmax(0, 1fr);
  }
  .x-filter-box__actions {
    justify-content: flex-end;
  }
}
</style>
