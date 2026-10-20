<script setup lang="ts">
import { RouterLink } from 'vue-router'
import { ShieldAlert } from '@lucide/vue'
import { Button } from '@/components/ui/button'
</script>
<template>
  <main class="grid min-h-svh place-items-center bg-background p-6">
    <section class="max-w-md rounded-xl border bg-card p-10 text-center">
      <ShieldAlert class="mx-auto mb-5 size-10 text-brand" aria-hidden="true" />
      <h1 class="text-2xl font-bold">관리자 권한이 필요합니다</h1>
      <p class="mt-3 text-muted-foreground">
        사용자와 역할은 관리자만 변경할 수 있습니다. 권한이 필요하면 플랫폼 관리자에게 문의해
        주세요.
      </p>
      <Button as-child class="mt-7"
        ><RouterLink to="/account">내 정보로 돌아가기</RouterLink></Button
      >
    </section>
  </main>
</template>
