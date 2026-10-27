<script setup lang="ts">
import { ShieldAlertIcon } from '@lucide/vue'
import { getSession } from '@/auth/session'
import { Button } from '@/components/ui/button'

// 관리자가 아닌 회원에게 운영 관리 레이아웃·메뉴·데이터 없이 이 안내만 보여 줍니다(S15P31A406-262).
const portalHome = getSession().portalHome()
</script>

<template>
  <main class="grid min-h-screen place-items-center bg-background p-6">
    <section class="flex max-w-sm flex-col items-center gap-4 text-center">
      <ShieldAlertIcon class="size-10 text-muted-foreground" aria-hidden="true" />
      <div class="space-y-1">
        <h1 class="text-lg font-bold text-foreground">권한이 없습니다</h1>
        <p class="text-sm text-muted-foreground">운영 관리는 관리자만 쓸 수 있습니다.</p>
      </div>
      <Button as="a" :href="portalHome">배포 포털로 가기</Button>
    </section>
  </main>
</template>
