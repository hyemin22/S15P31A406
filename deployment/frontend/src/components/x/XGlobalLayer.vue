<script setup lang="ts">
import XButton from './XButton.vue'
import XIcon from './XIcon.vue'
import XModal from './XModal.vue'
import { XModalHost, xGlobalState } from './global'

const TOAST_ICON = { blue: 'info-circle_solid', warning: 'alert-triangle_solid', success: 'check-circle_solid', error: 'alert-circle_solid' }
</script>

<template>
  <XModal
    v-for="dialog in xGlobalState.dialogs"
    :key="`dialog-${dialog.id}`"
    :open="true"
    :title="dialog.title"
    size="small"
    :alert="dialog.kind === 'confirm'"
    :closable="false"
    persistent
  >
    <p class="x-global-layer__message">{{ dialog.message }}</p>
    <template #action>
      <XButton v-if="dialog.kind === 'confirm'" :text="dialog.cancelText" @click="dialog.resolve(false)" />
      <XButton shape="solid" :color="dialog.okColor" :text="dialog.okText" @click="dialog.resolve(true)" />
    </template>
  </XModal>

  <XModal
    v-for="item in xGlobalState.modals"
    :key="`modal-${item.id}`"
    :open="true"
    :title="item.title"
    :size="item.size"
    :persistent="item.persistent"
    @close="item.resolve({ result: false, reason: 'dismiss' })"
  >
    <XModalHost :state="item" />
  </XModal>

  <div class="x-toast-region" role="status" aria-live="polite">
    <div
      v-for="toast in xGlobalState.toasts"
      :key="toast.id"
      class="x-toast"
      :class="`x-toast--${toast.color}`"
    >
      <XIcon :icon="toast.icon ?? TOAST_ICON[toast.color]" size="sm-md" />
      <span>{{ toast.text }}</span>
    </div>
  </div>

  <div v-if="xGlobalState.loadingCount > 0" class="x-loading" role="progressbar" aria-label="처리 중">
    <XIcon icon="loading-02" size="lg" />
  </div>
</template>

<style>
.x-global-layer__message {
  max-height: 100px;
  overflow-y: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.x-toast-region {
  position: fixed;
  top: var(--x-spacing-xl);
  left: 50%;
  z-index: 60;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--x-spacing-sm);
  transform: translateX(-50%);
  pointer-events: none;
}
.x-toast {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  max-width: min(480px, calc(100vw - 32px));
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-fg-neutral-bold);
  color: var(--x-color-bg-secondary);
  pointer-events: auto;
}
.x-toast--blue .x-icon {
  color: var(--x-color-fg-accent-blue);
}
.x-toast--warning .x-icon {
  color: var(--x-color-fg-warning);
}
.x-toast--success .x-icon {
  color: var(--x-color-bg-success);
}
.x-toast--error .x-icon {
  color: var(--x-color-badge-error-fg);
}
.x-toast .x-icon--solid-invert > svg > :not(:first-child) {
  stroke: var(--x-color-fg-neutral-bold);
}
.x-loading {
  position: fixed;
  inset: 0;
  z-index: 70;
  display: grid;
  place-items: center;
  background: rgb(255 255 255 / var(--x-opacity-dimmed));
  color: var(--x-color-fg-primary);
}
</style>
