<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  href: string | null | undefined
}>()

/** http · https 주소만 새 탭 링크로 엽니다. 값이 없거나 다른 형식이면 글자만 보여 줍니다. */
const isWebUrl = computed(() => {
  if (!props.href) return false
  try {
    return ['http:', 'https:'].includes(new URL(props.href).protocol)
  } catch {
    return false
  }
})
</script>

<template>
  <a
    v-if="isWebUrl"
    :href="href!"
    target="_blank"
    rel="noopener noreferrer"
    class="external-link"
  >
    <slot>{{ href }}</slot>
    <x-icon icon="link-external-01" size="xs" />
    <span class="sr-only">(새 탭에서 열림)</span>
  </a>
  <slot v-else>{{ href }}</slot>
</template>

<style scoped>
.external-link {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-primary);
  overflow-wrap: anywhere;
}
.external-link:hover {
  text-decoration: underline;
}
</style>
