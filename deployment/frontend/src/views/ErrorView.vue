<script setup lang="ts">
import { watchEffect } from 'vue'
import ErrorPage from '@/errors/ErrorPage.vue'
import { errorPages, errorStatus } from '@/errors/error-pages'

const props = withDefaults(defineProps<{ status?: number }>(), { status: 404 })
watchEffect(() => {
  document.title = `${errorStatus(props.status)} · ${errorPages[errorStatus(props.status)].title} | GSCode`
})
</script>

<template>
  <ErrorPage :status="status" />
</template>
