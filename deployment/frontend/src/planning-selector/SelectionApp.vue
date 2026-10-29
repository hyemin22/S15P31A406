<script setup lang="ts">
import { onMounted, ref } from 'vue'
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
  <main class="selection-app">
    <div class="selection-app__card">
      <SelectionForm
        v-if="state === 'editing' && question"
        :question="question"
        :busy="busy"
        @submit="send('answer', $event)"
        @cancel="send('cancel')"
      />
      <div v-else-if="state === 'done'" class="selection-app__done" role="status">
        <x-icon icon="check-circle" size="xl" class="selection-app__done-icon" />
        <h1 class="selection-app__done-title">선택을 저장했어요</h1>
        <p class="selection-app__muted">기획 대화에서 이어서 진행할게요. 이 화면은 닫아도 돼요.</p>
      </div>
      <p v-else-if="state === 'cancelled'" role="status">
        선택을 취소했어요. 기획 대화로 돌아가 주세요.
      </p>
      <p v-else-if="state === 'loading'" role="status">선택 화면을 준비하고 있어요.</p>
      <p v-if="error" role="alert" class="selection-app__error">{{ error }}</p>
    </div>
  </main>
</template>

<style scoped>
.selection-app {
  max-width: 672px;
  min-height: 100vh;
  margin: 0 auto;
  padding: var(--x-spacing-4xl) var(--x-spacing-lg-xl);
}
.selection-app__card {
  padding: var(--x-spacing-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.selection-app__done {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-5xl) 0;
  text-align: center;
}
.selection-app__done-icon {
  color: var(--x-color-fg-success);
}
.selection-app__done-title {
  font-size: 20px;
  font-weight: 600;
  line-height: 28px;
}
.selection-app__muted {
  color: var(--x-color-fg-secondary);
}
.selection-app__error {
  margin-top: var(--x-spacing-lg);
  color: var(--x-color-fg-error);
}
@media (min-width: 640px) {
  .selection-app {
    padding-top: var(--x-spacing-6xl);
    padding-bottom: var(--x-spacing-6xl);
  }
  .selection-app__card {
    padding: var(--x-spacing-3xl);
  }
}
</style>
