<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useXId } from './shared'
// 툴팁 모양(.x-tooltip, .x-tooltip--light)은 XTooltipButton의 스타일을 함께 씁니다.
import './XTooltipButton.vue'

type Direction =
  'top' | 'bottom' | 'left' | 'right' | 'top-start' | 'top-end' | 'bottom-start' | 'bottom-end'

const props = withDefaults(
  defineProps<{
    /** 툴팁을 붙일 요소의 id */
    targetId: string
    /** 툴팁 내용. default 슬롯으로 바꿀 수 있습니다. */
    content?: string
    direction?: Direction
    light?: boolean
    arrow?: boolean
  }>(),
  { content: undefined, direction: 'top', light: false, arrow: true },
)

/** 대상과 툴팁 사이 거리(px) */
const OFFSET = 8

const tooltipId = useXId('x-tooltip')
const visible = ref(false)
const position = ref({ top: 0, left: 0 })
let target: HTMLElement | null = null

const side = computed(() => props.direction.split('-')[0] as 'top' | 'bottom' | 'left' | 'right')

/** 대상 기준 좌표와, 툴팁 자신을 어느 쪽으로 밀지(transform)를 정합니다. */
function place() {
  if (!target) return
  const rect = target.getBoundingClientRect()
  const centerX = rect.left + rect.width / 2
  const centerY = rect.top + rect.height / 2
  const [main, align] = props.direction.split('-') as [string, string | undefined]
  const x = align === 'start' ? rect.left : align === 'end' ? rect.right : centerX
  if (main === 'top') position.value = { top: rect.top - OFFSET, left: x }
  else if (main === 'bottom') position.value = { top: rect.bottom + OFFSET, left: x }
  else if (main === 'left') position.value = { top: centerY, left: rect.left - OFFSET }
  else position.value = { top: centerY, left: rect.right + OFFSET }
}

const TRANSFORM: Record<Direction, string> = {
  top: 'translate(-50%, -100%)',
  'top-start': 'translate(0, -100%)',
  'top-end': 'translate(-100%, -100%)',
  bottom: 'translate(-50%, 0)',
  'bottom-start': 'translate(0, 0)',
  'bottom-end': 'translate(-100%, 0)',
  left: 'translate(-100%, -50%)',
  right: 'translate(0, -50%)',
}

const style = computed(() => ({
  top: `${position.value.top}px`,
  left: `${position.value.left}px`,
  transform: TRANSFORM[props.direction],
}))

function show() {
  place()
  visible.value = true
}
function hide() {
  visible.value = false
}
function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') hide()
}
function onViewportChange() {
  if (visible.value) place()
}

function addDescribedBy(el: HTMLElement) {
  const ids = (el.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean)
  if (!ids.includes(tooltipId)) el.setAttribute('aria-describedby', [...ids, tooltipId].join(' '))
}
function removeDescribedBy(el: HTMLElement) {
  const ids = (el.getAttribute('aria-describedby') ?? '')
    .split(/\s+/)
    .filter((id) => id && id !== tooltipId)
  if (ids.length) el.setAttribute('aria-describedby', ids.join(' '))
  else el.removeAttribute('aria-describedby')
}

function bind() {
  unbind()
  target = document.getElementById(props.targetId)
  if (!target) return
  target.addEventListener('mouseenter', show)
  target.addEventListener('mouseleave', hide)
  target.addEventListener('focusin', show)
  target.addEventListener('focusout', hide)
  addDescribedBy(target)
}

function unbind() {
  if (!target) return
  target.removeEventListener('mouseenter', show)
  target.removeEventListener('mouseleave', hide)
  target.removeEventListener('focusin', show)
  target.removeEventListener('focusout', hide)
  removeDescribedBy(target)
  target = null
  hide()
}

watch(visible, (value) => {
  if (value) {
    document.addEventListener('keydown', onKeydown)
    window.addEventListener('scroll', onViewportChange, true)
    window.addEventListener('resize', onViewportChange)
  } else {
    document.removeEventListener('keydown', onKeydown)
    window.removeEventListener('scroll', onViewportChange, true)
    window.removeEventListener('resize', onViewportChange)
  }
})

onMounted(() => {
  bind()
  // 대상이 툴팁보다 늦게 그려지는 경우를 위해 한 번 더 찾습니다.
  if (!target) void nextTick(bind)
})
watch(() => props.targetId, bind)
watch(() => props.direction, onViewportChange)
onBeforeUnmount(() => {
  unbind()
  document.removeEventListener('keydown', onKeydown)
  window.removeEventListener('scroll', onViewportChange, true)
  window.removeEventListener('resize', onViewportChange)
})
</script>

<template>
  <Teleport to="body">
    <div
      v-show="visible"
      :id="tooltipId"
      class="x-tooltip x-tooltip-float"
      :class="[
        `x-tooltip-float--${side}`,
        `x-tooltip-float--${direction}`,
        { 'x-tooltip--light': light },
      ]"
      :style="style"
      role="tooltip"
    >
      <slot>{{ content }}</slot>
      <svg
        v-if="arrow"
        class="x-tooltip__arrow x-tooltip-float__arrow"
        width="10"
        height="5"
        viewBox="0 0 30 10"
        aria-hidden="true"
      >
        <polygon points="0,0 30,0 15,10" />
      </svg>
    </div>
  </Teleport>
</template>

<style>
/* 이 저장소 추가: 고정 위치 상자가 대상 오른쪽 남은 폭으로 줄어 글자가 한 자씩 꺾이지 않게 내용 폭을 씁니다(최대 폭은 .x-tooltip). */
.x-tooltip-float {
  position: fixed;
  width: max-content;
  pointer-events: none;
}
.x-tooltip-float__arrow {
  position: absolute;
}
.x-tooltip-float--top .x-tooltip-float__arrow {
  top: 100%;
  left: 50%;
  transform: translateX(-50%);
}
.x-tooltip-float--bottom .x-tooltip-float__arrow {
  bottom: 100%;
  left: 50%;
  transform: translateX(-50%) rotate(180deg);
}
.x-tooltip-float--top-start .x-tooltip-float__arrow,
.x-tooltip-float--bottom-start .x-tooltip-float__arrow {
  left: var(--x-spacing-md);
  transform: none;
}
.x-tooltip-float--bottom-start .x-tooltip-float__arrow {
  transform: rotate(180deg);
}
.x-tooltip-float--top-end .x-tooltip-float__arrow,
.x-tooltip-float--bottom-end .x-tooltip-float__arrow {
  right: var(--x-spacing-md);
  left: auto;
  transform: none;
}
.x-tooltip-float--bottom-end .x-tooltip-float__arrow {
  transform: rotate(180deg);
}
.x-tooltip-float--left .x-tooltip-float__arrow {
  top: 50%;
  left: 100%;
  transform: translate(-25%, -50%) rotate(-90deg);
}
.x-tooltip-float--right .x-tooltip-float__arrow {
  top: 50%;
  right: 100%;
  transform: translate(25%, -50%) rotate(90deg);
}
</style>
