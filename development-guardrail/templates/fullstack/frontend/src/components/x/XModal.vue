<script setup lang="ts">
import {
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogOverlay,
  DialogPortal,
  DialogRoot,
  DialogTitle,
} from 'reka-ui'
import XIcon from './XIcon.vue'

const props = withDefaults(
  defineProps<{
    title?: string
    /** 화면 읽기 프로그램용 설명. 화면에는 보이지 않습니다. */
    description?: string
    size?: 'small' | 'medium' | 'large' | 'xlarge'
    /** 오른쪽 위 닫기 버튼 */
    closable?: boolean
    /** 바깥 클릭·Esc로 닫지 않습니다(입력 중인 창). */
    persistent?: boolean
    /** 바깥 클릭으로만 닫지 않고 Esc는 허용합니다(확인 창). */
    blockOutside?: boolean
    /** 확인 창처럼 결정을 요구하면 alertdialog로 알립니다. */
    alert?: boolean
  }>(),
  {
    title: undefined,
    description: undefined,
    size: 'medium',
    closable: true,
    persistent: false,
    blockOutside: undefined,
    alert: false,
  },
)

const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ close: [] }>()

function onOpenChange(value: boolean) {
  open.value = value
  if (!value) emit('close')
}

function preventIfPersistent(event: Event) {
  if (props.persistent) event.preventDefault()
}

// alert 창은 기본으로 바깥 클릭에 닫히지 않습니다(옛 AlertDialog와 같음).
function preventOutside(event: Event) {
  if (props.persistent || (props.blockOutside ?? props.alert)) event.preventDefault()
}
</script>

<template>
  <DialogRoot :open="open" @update:open="onOpenChange">
    <DialogPortal>
      <DialogOverlay class="x-modal__overlay" />
      <DialogContent
        class="x-modal"
        :class="`x-modal--${size}`"
        :role="alert ? 'alertdialog' : 'dialog'"
        v-bind="description ? {} : { 'aria-describedby': undefined }"
        @escape-key-down="preventIfPersistent"
        @pointer-down-outside="preventOutside"
        @interact-outside="preventOutside"
      >
        <header class="x-modal__header">
          <DialogTitle class="x-modal__title"><slot name="title">{{ title }}</slot></DialogTitle>
          <DialogClose v-if="closable" class="x-modal__close" aria-label="닫기">
            <XIcon icon="x-close" size="sm-md" />
          </DialogClose>
        </header>
        <DialogDescription v-if="description" class="sr-only">{{ description }}</DialogDescription>
        <div class="x-modal__body">
          <slot />
        </div>
        <footer v-if="$slots.action || $slots['left-action']" class="x-modal__footer">
          <div class="x-modal__footer-left"><slot name="left-action" /></div>
          <div class="x-modal__footer-right"><slot name="action" /></div>
        </footer>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>

<style>
.x-modal__overlay {
  position: fixed;
  inset: 0;
  z-index: 50;
  background: rgb(0 0 0 / var(--x-opacity-overlay));
  animation: x-modal-fade var(--x-modal-animation-duration) ease;
}
.x-modal {
  position: fixed;
  top: 50%;
  left: 50%;
  z-index: 51;
  display: flex;
  flex-direction: column;
  width: calc(100% - 32px);
  max-height: calc(100dvh - 48px);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  transform: translate(-50%, -50%);
  animation: x-modal-in var(--x-modal-animation-duration) ease;
  outline: none;
}
.x-modal--small {
  max-width: 400px;
}
.x-modal--medium {
  max-width: 600px;
}
.x-modal--large {
  max-width: 800px;
}
.x-modal--xlarge {
  max-width: 1080px;
}
.x-modal__header {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg-xl) var(--x-spacing-xl) var(--x-spacing-md);
}
.x-modal__title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
  overflow-wrap: anywhere;
}
.x-modal__close {
  display: inline-flex;
  flex: none;
  padding: var(--x-spacing-2xs);
  border: 0;
  border-radius: var(--x-radius-sm);
  background: none;
  color: var(--x-color-fg-neutral);
  cursor: pointer;
}
.x-modal__close:hover {
  background: var(--x-color-bg-hover);
  color: var(--x-color-fg-neutral-bold);
}
.x-modal__body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-height: 0;
  padding: 0 var(--x-spacing-xl);
  overflow-y: auto;
}
.x-modal__footer {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-lg-xl) var(--x-spacing-xl);
}
.x-modal__footer-left,
.x-modal__footer-right {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.x-modal__footer-right {
  margin-left: auto;
}
.x-modal__body:last-child {
  padding-bottom: var(--x-spacing-xl);
}
@keyframes x-modal-fade {
  from {
    opacity: 0;
  }
}
@keyframes x-modal-in {
  from {
    opacity: 0;
    transform: translate(-50%, calc(-50% + 8px));
  }
}
</style>
