<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { finishOnboarding } from '@/lib/onboarding'
import { pageGuide } from './pageGuides'

const props = defineProps<{ memberId: string }>()
const open = defineModel<boolean>('open', { required: true })
const route = useRoute()
const index = ref(0)
const moving = ref(false)
const card = ref<HTMLElement | null>(null)
const placement = ref<'top' | 'bottom' | 'center'>('center')
const cardPosition = ref({ left: '0px', top: '0px' })
const spotlight = ref<Record<string, string> | null>(null)
const arrowPosition = ref({ left: '0px', top: '0px' })
let revision = 0
let previousFocus: HTMLElement | null = null
let background: HTMLElement | null = null
let wasInert = false
let previousOverflow = ''
let frame = 0
let engaged = false
let observer: ResizeObserver | undefined
let openedPageName: string | undefined

const steps = computed(() => pageGuide(route.name, route.meta.title))
const step = computed(() => steps.value[index.value] ?? steps.value[0]!)
const last = computed(() => index.value === steps.value.length - 1)

function position() {
  if (!open.value || !card.value) return
  const margin = 12
  const gap = 16
  const width = card.value.offsetWidth
  const height = card.value.offsetHeight
  const viewportWidth = window.innerWidth
  const viewportHeight = window.innerHeight
  const target = document.querySelector<HTMLElement>(step.value.target)
  const bounds = target?.getBoundingClientRect()
  const visible = bounds && bounds.width > 0 && bounds.height > 0
  const left = visible ? Math.max(margin, bounds.left - 6) : 0
  const top = visible ? Math.max(margin, bounds.top - 6) : 0
  const right = visible ? Math.min(viewportWidth - margin, bounds.right + 6) : 0
  const bottom = visible ? Math.min(viewportHeight - margin, bounds.bottom + 6) : 0
  spotlight.value = visible
    ? {
        left: `${left}px`,
        top: `${top}px`,
        width: `${Math.max(0, right - left)}px`,
        height: `${Math.max(0, bottom - top)}px`,
      }
    : null
  let cardLeft = (viewportWidth - width) / 2
  let cardTop = (viewportHeight - height) / 2
  placement.value = 'center'
  if (visible) {
    cardLeft = Math.min(viewportWidth - width - margin, Math.max(margin, left))
    if (bottom + gap + height <= viewportHeight - margin) {
      cardTop = bottom + gap
      placement.value = 'bottom'
    } else if (top - gap - height >= margin) {
      cardTop = top - gap - height
      placement.value = 'top'
    }
    arrowPosition.value = {
      left: `${cardLeft + Math.min(width - 24, Math.max(24, (left + right) / 2 - cardLeft)) - 6}px`,
      top: `${placement.value === 'bottom' ? cardTop - 6 : cardTop + height - 6}px`,
    }
  }
  cardPosition.value = {
    left: `${Math.max(margin, cardLeft)}px`,
    top: `${Math.max(margin, cardTop)}px`,
  }
}

function schedulePosition() {
  cancelAnimationFrame(frame)
  frame = requestAnimationFrame(position)
}

async function go(next: number) {
  const current = ++revision
  moving.value = true
  index.value = next
  try {
    if (current !== revision || !open.value) return
    moving.value = false
    await nextTick()
    document
      .querySelector<HTMLElement>(step.value.target)
      ?.scrollIntoView?.({ block: 'center', behavior: 'instant' })
    position()
    observer?.disconnect()
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(schedulePosition)
      const target = document.querySelector(step.value.target)
      if (target) observer.observe(target)
      if (card.value) observer.observe(card.value)
    }
    card.value?.querySelector<HTMLElement>('[data-tour-next]')?.focus()
  } catch {
    if (current === revision && open.value) close('skipped')
  } finally {
    if (current === revision) moving.value = false
  }
}

function close(status: 'completed' | 'skipped') {
  finishOnboarding(props.memberId, status, openedPageName)
  open.value = false
}

function keydown(event: KeyboardEvent) {
  if (!open.value) return
  if (event.key === 'Escape') {
    event.preventDefault()
    close('skipped')
  }
  if (event.key !== 'Tab' || !card.value) return
  const buttons = [...card.value.querySelectorAll<HTMLButtonElement>('button:not(:disabled)')]
  const first = buttons[0]
  const final = buttons[buttons.length - 1]
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    final?.focus()
  } else if (!event.shiftKey && document.activeElement === final) {
    event.preventDefault()
    first?.focus()
  }
}

function release() {
  revision += 1
  cancelAnimationFrame(frame)
  observer?.disconnect()
  window.removeEventListener('resize', schedulePosition)
  window.removeEventListener('scroll', schedulePosition, true)
  document.removeEventListener('keydown', keydown, true)
  if (engaged) {
    engaged = false
    if (!wasInert) background?.removeAttribute('inert')
    document.body.style.overflow = previousOverflow
    background = null
    if (previousFocus?.isConnected && previousFocus !== document.body) previousFocus.focus()
    else document.getElementById('app-gnb-help')?.focus()
  }
}

watch(
  open,
  async (value) => {
    if (!value) {
      release()
      return
    }
    const opening = ++revision
    openedPageName = typeof route.name === 'string' ? route.name : undefined
    await nextTick()
    if (!open.value || opening !== revision) return
    previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    engaged = true
    background = document.querySelector<HTMLElement>('.app-shell')
    wasInert = background?.hasAttribute('inert') ?? false
    background?.setAttribute('inert', '')
    previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    window.addEventListener('resize', schedulePosition)
    window.addEventListener('scroll', schedulePosition, true)
    document.addEventListener('keydown', keydown, true)
    void go(0)
  },
  { immediate: true, flush: 'post' },
)
watch(
  () => route.fullPath,
  () => {
    if (open.value) close('skipped')
  },
)
onBeforeUnmount(release)
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="onboarding-tour" :class="{ 'onboarding-tour--plain': !spotlight }">
      <div v-if="spotlight" class="onboarding-tour__spotlight" :style="spotlight" />
      <div v-if="placement !== 'center'" class="onboarding-tour__arrow" :style="arrowPosition" />
      <section
        ref="card"
        class="onboarding-tour__card"
        :style="cardPosition"
        role="dialog"
        aria-modal="true"
        aria-labelledby="onboarding-title"
        aria-describedby="onboarding-description"
        :aria-busy="moving"
        tabindex="-1"
      >
        <x-box auto-layout="row" justify="between" align="center" contents-gap="medium">
          <h2 id="onboarding-title" class="onboarding-tour__title">{{ step.title }}</h2>
          <x-button
            shape="borderless"
            icon="x-close"
            aria-label="시작 안내 닫기"
            @click="close('skipped')"
          />
        </x-box>
        <p id="onboarding-description" class="onboarding-tour__description">{{ step.text }}</p>
        <x-box auto-layout="row" justify="between" align="center" contents-gap="medium" wrap>
          <span class="onboarding-tour__count" aria-live="polite"
            >{{ index + 1 }} / {{ steps.length }}</span
          >
          <x-box auto-layout="row" contents-gap="small" align="center">
            <x-button shape="borderless" text="건너뛰기" @click="close('skipped')" />
            <x-button
              icon="chevron-left"
              text="이전"
              :disabled="index === 0 || moving"
              @click="go(index - 1)"
            />
            <x-button
              data-tour-next
              shape="solid"
              color="primary"
              :text="last ? '확인' : '다음'"
              :trailing-icon="last ? undefined : 'chevron-right'"
              :disabled="moving"
              @click="last ? close('completed') : go(index + 1)"
            />
          </x-box>
        </x-box>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.onboarding-tour {
  position: fixed;
  inset: 0;
  z-index: 100;
  --tour-dim: color-mix(in srgb, var(--x-color-fg-base) var(--x-opacity-overlay), transparent);
}
.onboarding-tour--plain {
  background: var(--tour-dim);
}
.onboarding-tour__spotlight {
  position: fixed;
  border-radius: var(--x-radius-md);
  box-shadow: 0 0 0 100vmax var(--tour-dim);
  outline: var(--x-spacing-2xs) solid var(--x-color-border-primary);
  pointer-events: none;
}
.onboarding-tour__card {
  position: fixed;
  width: min(26rem, calc(100vw - 2 * var(--x-spacing-md)));
  max-height: calc(100dvh - 2 * var(--x-spacing-md));
  overflow: auto;
  padding: var(--x-spacing-xl);
  border: 1px solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  box-shadow: 0 var(--x-spacing-sm) var(--x-spacing-xl) var(--tour-dim);
}
.onboarding-tour__arrow {
  position: fixed;
  width: var(--x-spacing-md);
  height: var(--x-spacing-md);
  transform: rotate(45deg);
  background: var(--x-color-bg-base);
}
.onboarding-tour__title {
  margin: 0;
  font-size: 1rem;
  font-weight: 600;
}
.onboarding-tour__description {
  margin: var(--x-spacing-lg) 0 var(--x-spacing-xl);
  line-height: 1.7;
}
.onboarding-tour__count {
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
@media (max-width: 480px) {
  .onboarding-tour__card {
    padding: var(--x-spacing-lg);
  }
}
</style>
