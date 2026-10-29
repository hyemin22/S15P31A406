<script setup lang="ts">
import { computed, useSlots } from 'vue'
import XIcon from './XIcon.vue'
import XTooltipButton from './XTooltipButton.vue'
import { gapValue, type XGap } from './shared'

const props = withDefaults(
  defineProps<{
    autoLayout?: 'row' | 'column'
    contentsGap?: XGap
    /** 헤더·콘텐츠·푸터 사이 간격 */
    gap?: XGap
    headerGap?: XGap
    footerGap?: XGap
    title?: string
    subtext?: string
    /** 제목 앞 막대 표시 */
    bullet?: boolean
    required?: boolean
    /** 제목 옆 도움말 툴팁 */
    info?: string
    toggleable?: boolean
    showToggleBtn?: boolean
    expandIcon?: string
    collapseIcon?: string
    /** 이 저장소 추가: 자식 정렬 (CSS align-items·justify-content 값) */
    align?: 'start' | 'center' | 'end' | 'stretch' | 'baseline'
    justify?: 'start' | 'center' | 'end' | 'between'
    wrap?: boolean
    /** 이 저장소 추가: 제목을 그릴 태그. 기본 h3 */
    titleTag?: 'h2' | 'h3' | 'h4' | 'div'
  }>(),
  {
    autoLayout: 'column',
    contentsGap: undefined,
    gap: 'medium',
    headerGap: undefined,
    footerGap: undefined,
    title: undefined,
    subtext: undefined,
    bullet: false,
    required: false,
    info: undefined,
    toggleable: false,
    showToggleBtn: true,
    expandIcon: 'chevron-down',
    collapseIcon: 'chevron-up',
    align: undefined,
    justify: undefined,
    wrap: false,
    titleTag: 'h3',
  },
)

const expanded = defineModel<boolean>({ default: true })
const slots = useSlots()

const hasHeader = computed(
  () => !!(props.title || props.subtext || slots.title || slots.subtext || slots.header || slots.action || slots.badge),
)
const hasFooter = computed(() => !!(slots.footer || slots['footer-area']))
const framed = computed(() => hasHeader.value || hasFooter.value)

const justifyMap = { start: 'flex-start', center: 'center', end: 'flex-end', between: 'space-between' }
const alignMap = { start: 'flex-start', center: 'center', end: 'flex-end', stretch: 'stretch', baseline: 'baseline' }

const contentStyle = computed(() => ({
  flexDirection: props.autoLayout,
  gap: gapValue(props.contentsGap),
  alignItems: props.align ? alignMap[props.align] : undefined,
  justifyContent: props.justify ? justifyMap[props.justify] : undefined,
  flexWrap: props.wrap ? ('wrap' as const) : undefined,
}))
</script>

<template>
  <div v-if="!framed" class="x-box x-box__contents" :style="contentStyle">
    <slot />
  </div>
  <section v-else class="x-box x-box--framed" :style="{ gap: gapValue(gap) }">
    <slot name="header">
      <div class="x-box__header" :style="{ gap: gapValue(headerGap) }">
        <div class="x-box__heading">
          <component :is="titleTag" v-if="title || $slots.title" class="x-box__title" :class="{ 'x-box__title--bullet': bullet }">
            <span v-if="required" class="x-box__required" aria-hidden="true">*</span>
            <slot name="title">{{ title }}</slot>
          </component>
          <XTooltipButton v-if="info" :text="info" size="xsmall" />
          <slot name="badge" />
          <p v-if="subtext || $slots.subtext" class="x-box__subtext">
            <slot name="subtext">{{ subtext }}</slot>
          </p>
        </div>
        <div v-if="$slots.action || (toggleable && showToggleBtn)" class="x-box__action">
          <slot name="action" />
          <button
            v-if="toggleable && showToggleBtn"
            type="button"
            class="x-box__toggle"
            :aria-expanded="expanded"
            :aria-label="expanded ? '접기' : '펼치기'"
            @click="expanded = !expanded"
          >
            <XIcon :icon="expanded ? collapseIcon : expandIcon" size="sm-md" />
          </button>
        </div>
      </div>
    </slot>
    <div v-show="!toggleable || expanded" class="x-box__contents" :style="contentStyle">
      <slot />
    </div>
    <slot name="footer-area">
      <div v-if="$slots.footer" class="x-box__footer" :style="{ gap: gapValue(footerGap) }">
        <slot name="footer" />
      </div>
    </slot>
  </section>
</template>

<style>
.x-box {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.x-box__contents {
  display: flex;
  min-width: 0;
}
.x-box__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  min-height: var(--x-size-base-sm-md);
}
.x-box__heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
  min-width: 0;
}
.x-box__title {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-2xs);
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
  color: var(--x-color-fg-base);
}
.x-box__title--bullet::before {
  content: '';
  width: 3px;
  height: 16px;
  margin-right: var(--x-spacing-xs);
  border-radius: var(--x-radius-xs);
  background: var(--x-color-bg-primary);
}
.x-box__required {
  color: var(--x-color-fg-error);
}
.x-box__subtext {
  flex-basis: 100%;
  color: var(--x-color-fg-tertiary);
}
.x-box__action {
  display: flex;
  flex: none;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.x-box__toggle {
  display: inline-flex;
  padding: 0;
  border: 0;
  background: none;
  color: var(--x-color-fg-neutral);
  cursor: pointer;
}
.x-box__footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--x-spacing-sm);
}
</style>
