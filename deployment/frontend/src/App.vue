<script setup lang="ts">
import { watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { getSession } from '@/auth/runtime'
import { hasRequiredRole } from '@/auth/guard'
const session = getSession()
const route = useRoute()
const router = useRouter()
watch(session.info, (info) => {
  if (!info && route.meta.requiresAuth) void router.replace('/login')
  else if (info && !hasRequiredRole(info.roles, route.meta)) void router.replace('/forbidden')
})
</script>

<template>
  <RouterView />
</template>
