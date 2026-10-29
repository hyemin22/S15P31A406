<script lang="ts">
import type { InjectionKey, VNodeChild } from 'vue'

export type XTabValue = string | number

/** x-tab이 자기 라벨을 x-tab-box에 등록하는 항목 */
export interface XTabEntry {
  readonly value: XTabValue
  readonly disabled: boolean
  readonly tabId: string
  readonly panelId: string
  renderLabel: () => VNodeChild
}

export interface XTabBoxContext {
  register: (entry: XTabEntry) => void
  unregister: (entry: XTabEntry) => void
  isActive: (value: XTabValue) => boolean
}

export const X_TAB_BOX_KEY: InjectionKey<XTabBoxContext> = Symbol('x-tab-box')
</script>

<script setup lang="ts">
import { computed, provide, shallowReactive, type FunctionalComponent } from 'vue'

const props = withDefaults(
  defineProps<{
    /** basic: main tab, underline: sub tab */
    shape?: 'basic' | 'underline'
    /** 탭 라벨이 폭을 나눠 채웁니다. */
    fullLabel?: boolean
    /** 전환 전에 부릅니다. false(또는 false로 끝나는 Promise)를 돌려주면 전환을 취소합니다. */
    onTabChange?: (
      next: XTabValue,
      prev: XTabValue | undefined,
    ) => boolean | void | Promise<boolean | void>
    /** 이 저장소 추가: 탭 묶음 이름(화면 읽기 프로그램용) */
    label?: string
  }>(),
  { shape: 'basic', fullLabel: false, onTabChange: undefined, label: undefined },
)

const current = defineModel<XTabValue>('currentTab')

const tabs = shallowReactive<XTabEntry[]>([])
const buttons = new Map<string, HTMLButtonElement>()

/** 지정한 탭이 없거나 아직 등록되지 않았으면 첫 사용 가능 탭을 보입니다. */
const activeValue = computed<XTabValue | undefined>(() => {
  if (current.value !== undefined && tabs.some((tab) => tab.value === current.value))
    return current.value
  return tabs.find((tab) => !tab.disabled)?.value
})

provide(X_TAB_BOX_KEY, {
  register: (entry) => tabs.push(entry),
  unregister: (entry) => {
    const index = tabs.indexOf(entry)
    if (index >= 0) tabs.splice(index, 1)
  },
  isActive: (value) => activeValue.value === value,
})

let request = 0

async function select(tab: XTabEntry) {
  if (tab.disabled || tab.value === activeValue.value) return
  const ticket = ++request
  const prev = activeValue.value
  if (props.onTabChange) {
    const allowed = await props.onTabChange(tab.value, prev)
    if (allowed === false || ticket !== request) return
  }
  current.value = tab.value
}

function moveFocus(event: KeyboardEvent, index: number) {
  const enabled = tabs.filter((tab) => !tab.disabled)
  if (!enabled.length) return
  const position = enabled.indexOf(tabs[index]!)
  let target: XTabEntry | undefined
  if (event.key === 'ArrowRight') target = enabled[(position + 1) % enabled.length]
  else if (event.key === 'ArrowLeft')
    target = enabled[(position - 1 + enabled.length) % enabled.length]
  else if (event.key === 'Home') target = enabled[0]
  else if (event.key === 'End') target = enabled[enabled.length - 1]
  if (!target) return
  event.preventDefault()
  buttons.get(target.tabId)?.focus()
  void select(target)
}

function setButton(el: unknown, tab: XTabEntry) {
  if (el instanceof HTMLButtonElement) buttons.set(tab.tabId, el)
  else buttons.delete(tab.tabId)
}

const TabLabel: FunctionalComponent<{ entry: XTabEntry }> = (labelProps) =>
  labelProps.entry.renderLabel() as ReturnType<FunctionalComponent>
</script>

<template>
  <div class="x-tab-box" :class="[`x-tab-box--${shape}`, { 'x-tab-box--full': fullLabel }]">
    <div class="x-tab-box__list" role="tablist" aria-orientation="horizontal" :aria-label="label">
      <button
        v-for="(tab, index) in tabs"
        :id="tab.tabId"
        :key="tab.tabId"
        :ref="(el) => setButton(el, tab)"
        type="button"
        role="tab"
        class="x-tab-box__tab"
        :class="{ 'x-tab-box__tab--active': tab.value === activeValue }"
        :aria-selected="tab.value === activeValue"
        :aria-controls="tab.value === activeValue ? tab.panelId : undefined"
        :tabindex="tab.value === activeValue ? 0 : -1"
        :disabled="tab.disabled"
        @click="select(tab)"
        @keydown="moveFocus($event, index)"
      >
        <TabLabel :entry="tab" />
      </button>
    </div>
    <div class="x-tab-box__panels">
      <slot />
    </div>
  </div>
</template>

<style>
.x-tab-box {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-width: 0;
}
.x-tab-box__list {
  display: flex;
  align-items: stretch;
  min-width: 0;
  overflow-x: auto;
  scrollbar-width: thin;
}
.x-tab-box__tab {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-xs);
  height: calc(var(--x-size-base-md) + var(--x-spacing-2xs));
  padding: 0 var(--x-spacing-lg);
  border: 0;
  background: transparent;
  color: var(--x-color-fg-secondary);
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
  white-space: nowrap;
  cursor: pointer;
  transition:
    color 0.15s,
    box-shadow 0.15s;
}
.x-tab-box__tab:hover:not(:disabled, .x-tab-box__tab--active) {
  color: var(--x-color-fg-base);
}
.x-tab-box__tab:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 2px var(--x-color-effect-focus-primary);
}
.x-tab-box__tab:disabled {
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-tab-box__tab--active,
.x-tab-box__tab--active:focus-visible {
  color: var(--x-color-fg-primary);
  box-shadow: inset 0 calc(-1 * var(--x-border-width-lg)) 0 var(--x-color-border-primary);
}
.x-tab-box--full .x-tab-box__tab {
  flex: 1 1 0%;
  min-width: 0;
}

/* underline: 회색 1px 선 위 선택만 primary 2px */
.x-tab-box--underline .x-tab-box__list {
  box-shadow: inset 0 calc(-1 * var(--x-border-width-md)) 0 var(--x-color-border-base);
}
.x-tab-box--underline .x-tab-box__tab {
  padding: 0 var(--x-spacing-md);
  font-size: 13px;
  font-weight: 500;
}
.x-tab-box--underline .x-tab-box__tab--active {
  font-weight: 600;
}
.x-tab-box__panels {
  min-width: 0;
}
</style>
