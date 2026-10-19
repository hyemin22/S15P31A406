<script setup lang="ts">
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
</script>

<template>
  <main class="mx-auto flex min-h-svh max-w-3xl flex-col justify-center gap-6 p-6">
    <Card>
      <CardHeader>
        <CardTitle>GSCode 앱</CardTitle>
        <CardDescription>PLAN.md의 기획대로 이 화면부터 만들어 갑니다.</CardDescription>
      </CardHeader>
      <CardContent class="text-sm text-muted-foreground">
        화면은 src/views, 공통 컴포넌트는 src/components에 둡니다.
      </CardContent>
    </Card>
  </main>
</template>
