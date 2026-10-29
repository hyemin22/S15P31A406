<script setup lang="ts">
import { onMounted, ref } from 'vue'

import { fetchSamples, type Sample } from '@/api/sample'
import type { XTableColumn } from '@/components/x'

const samples = ref<Sample[]>([])
const loading = ref(true)
const errorMessage = ref<string | null>(null)

const columns: XTableColumn[] = [
  { key: 'name', label: '이름', width: '200px' },
  { key: 'description', label: '설명' },
]

onMounted(async () => {
  try {
    samples.value = await fetchSamples()
  } catch {
    errorMessage.value = '샘플 데이터를 불러오지 못했습니다. 백엔드가 실행 중인지 확인하세요.'
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <main class="home">
    <x-header text="GSCode 앱" subtext="PLAN.md의 기획대로 이 화면부터 만들어 갑니다." size="h3" as="h1" />
    <x-page-contents>
      <p v-if="errorMessage" class="x-fc--error" role="alert">{{ errorMessage }}</p>
      <template v-else>
        <x-action-bar :total="samples.length" />
        <x-table
          :columns="columns"
          :rows="samples"
          row-key="sampleId"
          :loading="loading"
          numbered
          caption="샘플 목록"
        />
      </template>
    </x-page-contents>
  </main>
</template>

<style scoped>
.home {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-height: 100svh;
  padding: var(--x-spacing-lg-xl);
}
</style>
