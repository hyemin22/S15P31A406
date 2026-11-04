<script setup lang="ts">
import { computed } from 'vue'
import {
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuItemIndicator,
  DropdownMenuPortal,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuRoot,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from 'reka-ui'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import XBadge from './XBadge.vue'
import XIcon from './XIcon.vue'
import type { XBadgeColor } from './shared'

export interface XDropHolderItem {
  value: unknown
  text: string
  icon?: string
  disabled?: boolean
  /** 삭제처럼 위험한 항목은 빨간 글자 */
  color?: 'error'
  /** 이 저장소 추가: 화면 이동 항목(RouterLink로 그림) */
  to?: RouteLocationRaw
  /** 이 저장소 추가: 글자 뒤 작은 배지 */
  badge?: { text: string; color: XBadgeColor }
  /** 이 저장소 추가: 화면 읽기 프로그램에만 읽히는 덧붙임 글자 */
  srText?: string
  /** 이 저장소 추가: 항목 앞 구분선 */
  separator?: boolean
  /** 이 저장소 추가: 지금 보고 있는 화면(aria-current="page") */
  current?: boolean
}

const props = withDefaults(
  defineProps<{
    items?: XDropHolderItem[]
    /** 선택 항목에 체크 표시(v-model) */
    showSelected?: boolean
    /** 목록을 트리거의 어느 쪽 끝에 맞출지 */
    align?: 'start' | 'end'
    /** 이 저장소 추가: 목록을 트리거의 어느 쪽에 펼칠지(기본 아래) */
    side?: 'top' | 'right' | 'bottom' | 'left'
    /** 이 저장소 추가: 트리거를 막습니다. */
    disabled?: boolean
  }>(),
  { items: () => [], showSelected: false, align: 'start', side: 'bottom', disabled: false },
)

const model = defineModel<unknown>()
/** 이 저장소 추가: 열림 상태(v-model:open) */
const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ 'click-menu': [item: XDropHolderItem] }>()

defineSlots<{
  default?: (props: { opened: boolean }) => unknown
  header?: () => unknown
  menu?: (props: { items: XDropHolderItem[]; close: () => void }) => unknown
}>()

/** 라디오 묶음은 문자열 값만 받으므로 순번으로 선택 항목을 나타냅니다. */
const selectedKey = computed(() => {
  const index = props.items.findIndex((item) => item.value === model.value)
  return index >= 0 ? String(index) : undefined
})

function choose(item: XDropHolderItem) {
  if (item.disabled) return
  if (props.showSelected) model.value = item.value
  emit('click-menu', item)
}

function close() {
  open.value = false
}
</script>

<template>
  <DropdownMenuRoot v-model:open="open" :modal="false">
    <DropdownMenuTrigger as-child :disabled="disabled">
      <slot :opened="open" />
    </DropdownMenuTrigger>
    <DropdownMenuPortal>
      <DropdownMenuContent
        class="x-drop-holder__menu"
        :align="align"
        :side="side"
        :side-offset="4"
        :collision-padding="8"
      >
        <div v-if="$slots.header" class="x-drop-holder__header"><slot name="header" /></div>
        <slot name="menu" :items="items" :close="close">
          <DropdownMenuRadioGroup v-if="showSelected" :model-value="selectedKey">
            <DropdownMenuRadioItem
              v-for="(item, index) in items"
              :key="index"
              :value="String(index)"
              :disabled="item.disabled"
              class="x-drop-holder__item"
              :class="{ 'x-drop-holder__item--error': item.color === 'error' }"
              @select="choose(item)"
            >
              <XIcon v-if="item.icon" :icon="item.icon" size="sm" />
              <span class="x-drop-holder__text">{{ item.text }}</span>
              <DropdownMenuItemIndicator class="x-drop-holder__check">
                <XIcon icon="check" size="sm" />
              </DropdownMenuItemIndicator>
            </DropdownMenuRadioItem>
          </DropdownMenuRadioGroup>
          <template v-for="(item, index) in items" v-else :key="index">
            <DropdownMenuSeparator v-if="item.separator" class="x-drop-holder__separator" />
            <DropdownMenuItem
              :as-child="!!item.to && !item.disabled"
              :disabled="item.disabled"
              class="x-drop-holder__item"
              :class="{ 'x-drop-holder__item--error': item.color === 'error' }"
              @select="choose(item)"
            >
              <component
                :is="item.to && !item.disabled ? RouterLink : 'div'"
                v-bind="item.to && !item.disabled ? { to: item.to } : {}"
                :aria-current="item.current ? 'page' : undefined"
                class="x-drop-holder__item-inner"
              >
                <XIcon v-if="item.icon" :icon="item.icon" size="sm" />
                <span class="x-drop-holder__text"
                  >{{ item.text }}<span v-if="item.srText" class="sr-only">{{ item.srText }}</span></span
                >
                <XBadge v-if="item.badge" :text="item.badge.text" :color="item.badge.color" size="small" />
              </component>
            </DropdownMenuItem>
          </template>
        </slot>
      </DropdownMenuContent>
    </DropdownMenuPortal>
  </DropdownMenuRoot>
</template>

<style>
.x-drop-holder__menu {
  z-index: 60;
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: max(var(--reka-dropdown-menu-trigger-width), var(--x-size-base-6xl));
  max-width: min(360px, calc(100vw - 16px));
  max-height: min(320px, var(--reka-dropdown-menu-content-available-height));
  padding: var(--x-spacing-xs);
  overflow-y: auto;
  border: var(--x-border-width-control) solid var(--x-color-border-primary);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
  outline: none;
}
.x-drop-holder__header {
  padding: var(--x-spacing-xs) var(--x-spacing-xs) var(--x-spacing-sm);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  margin-bottom: var(--x-spacing-2xs);
}
.x-drop-holder__item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm-md);
  padding: var(--x-spacing-xs) calc(var(--x-spacing-xs) + var(--x-spacing-2xs));
  border-radius: var(--x-radius-sm);
  color: var(--x-color-fg-base);
  cursor: pointer;
  outline: none;
  user-select: none;
}
.x-drop-holder__item[data-highlighted] {
  background: var(--x-color-bg-hover);
}
.x-drop-holder__item[data-state='checked'] {
  color: var(--x-color-fg-primary-bold);
  font-weight: 600;
}
.x-drop-holder__item[data-disabled] {
  color: var(--x-color-fg-disabled);
  cursor: not-allowed;
}
.x-drop-holder__item--error {
  color: var(--x-color-fg-error);
}
.x-drop-holder__item-inner {
  display: flex;
  flex: 1 1 auto;
  align-items: center;
  gap: var(--x-spacing-sm);
  min-width: 0;
  color: inherit;
}
.x-drop-holder__separator {
  height: var(--x-border-width-md);
  margin: var(--x-spacing-2xs) 0;
  background: var(--x-color-border-base);
}
.x-drop-holder__text {
  flex: 1 1 auto;
  min-width: 0;
  overflow-wrap: anywhere;
}
.x-drop-holder__check {
  display: inline-flex;
  margin-left: auto;
  color: var(--x-color-fg-primary);
}
</style>
