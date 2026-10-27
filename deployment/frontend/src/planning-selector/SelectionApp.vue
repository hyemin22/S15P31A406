<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { CheckCircleIcon } from '@lucide/vue'
import SelectionForm from './SelectionForm.vue'
import type { SelectionAnswer, SelectionQuestion } from './types'

const question = ref<SelectionQuestion | null>(null)
const state = ref<'loading' | 'editing' | 'done' | 'cancelled' | 'error'>('loading')
const busy = ref(false)
const error = ref('')
onMounted(async () => {
  try {
    const response = await fetch('api/question', { cache: 'no-store' })
    if (!response.ok) throw new Error('Question unavailable')
    const received: SelectionQuestion = await response.json()
    // 이전 도우미가 빈 목록을 null 또는 {}로 보낸 경우도 배열로 정규화합니다.
    question.value = {
      ...received,
      exclusive: Array.isArray(received.exclusive) ? received.exclusive : [],
    }
    state.value = 'editing'
  } catch {
    state.value = 'error'
    error.value = '선택 화면을 불러오지 못했어요. 기획 대화에서 다시 열어 주세요.'
  }
})
async function send(action: 'answer' | 'cancel', answer?: SelectionAnswer) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const response = await fetch(`api/${action}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(answer ?? {}),
    })
    if (!response.ok) throw new Error('Save failed')
    state.value = action === 'answer' ? 'done' : 'cancelled'
  } catch {
    error.value = '선택을 저장하지 못했어요. 고른 항목을 확인하고 다시 눌러 주세요.'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <main class="mx-auto min-h-screen max-w-2xl px-5 py-10 sm:py-14">
    <div class="rounded-2xl border bg-card p-6 shadow-sm sm:p-8">
      <SelectionForm
        v-if="state === 'editing' && question"
        :question="question"
        :busy="busy"
        @submit="send('answer', $event)"
        @cancel="send('cancel')"
      />
      <div v-else-if="state === 'done'" class="space-y-3 py-12 text-center" role="status">
        <CheckCircleIcon class="mx-auto size-10 text-success" aria-hidden="true" />
        <h1 class="text-xl font-bold">선택을 저장했어요</h1>
        <p class="text-muted-foreground">기획 대화에서 이어서 진행할게요. 이 화면은 닫아도 돼요.</p>
      </div>
      <p v-else-if="state === 'cancelled'" role="status">
        선택을 취소했어요. 기획 대화로 돌아가 주세요.
      </p>
      <p v-else-if="state === 'loading'" role="status">선택 화면을 준비하고 있어요.</p>
      <p v-if="error" role="alert" class="mt-4 text-destructive">{{ error }}</p>
    </div>
  </main>
</template>
