<script setup lang="ts">
import { onMounted, ref } from 'vue'

import { fetchSamples, type Sample } from '@/api/sample'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'

const samples = ref<Sample[]>([])
const errorMessage = ref<string | null>(null)

onMounted(async () => {
  try {
    samples.value = await fetchSamples()
  } catch {
    errorMessage.value = '샘플 데이터를 불러오지 못했습니다. 백엔드가 실행 중인지 확인하세요.'
  }
})
</script>

<template>
  <main class="mx-auto flex min-h-svh max-w-3xl flex-col justify-center gap-6 p-6">
    <Card>
      <CardHeader>
        <CardTitle>GSCode 앱</CardTitle>
        <CardDescription>PLAN.md의 기획대로 이 화면부터 만들어 갑니다.</CardDescription>
      </CardHeader>
      <CardContent>
        <p v-if="errorMessage" class="text-sm text-destructive">{{ errorMessage }}</p>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>이름</TableHead>
              <TableHead>설명</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="sample in samples" :key="sample.sampleId">
              <TableCell>{{ sample.name }}</TableCell>
              <TableCell>{{ sample.description }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  </main>
</template>
