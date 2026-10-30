<script lang="ts">
/** 창에 보여 주는 공개 심사 판정 */
export interface ReviewComment {
  /** 심사 결과(승인, 보완 요청, 지난 기록의 반려) */
  result: string
  /** 판정 일시('MM.DD HH:mm'). 값이 없으면 null입니다. */
  decidedAt: string | null
  comment: string
}

export const REVIEW_LABELS = {
  APPROVED: '승인',
  CHANGE_REQUIRED: '보완 요청',
  REJECTED: '반려',
  PROMOTING: '승인됨 · 공개 전환 중',
  PROMOTION_FAILED: '승인되었으나 거부됨',
} as const
</script>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { RouterLink } from 'vue-router'

/**
 * 승인자가 공개 요청을 심사하며 남긴 의견을 창으로 보여 줍니다. 앱 진행 단계와 대시보드가 함께 씁니다.
 * 창을 여는 버튼은 trigger 슬롯에 넣습니다. 의견을 열 때 받아 오면 그동안 [loading], 실패하면 [error]를 넘깁니다.
 */
defineProps<{
  review: ReviewComment | null
  loading?: boolean
  error?: string
  /** 창 아래 「공개 요청 자세히 보기」가 여는 공개 요청 현황 화면의 공개 요청 ID */
  publishRequestId: number
}>()

const emit = defineEmits<{
  'update:open': [open: boolean]
  /** 의견을 다시 받아 옵니다. */
  retry: []
}>()

const open = ref(false)

// 부모가 처음 열 때 의견을 받아 오도록 열림 · 닫힘을 알립니다.
watch(open, (value) => emit('update:open', value))
</script>

<template>
  <!-- 창을 여는 버튼(trigger 슬롯)을 누르면 엽니다. 감싼 요소는 배치에 끼어들지 않습니다. -->
  <span class="review-trigger" @click="open = true">
    <slot name="trigger" />
  </span>
  <x-modal v-model:open="open" size="small" title="공개 심사 의견">
    <p class="x-fc--tertiary hp-fs--sm">승인자가 공개 요청을 심사하며 남긴 의견입니다.</p>
    <p v-if="loading" role="status" class="x-fc--secondary hp-fs--sm">의견을 불러오는 중입니다.</p>
    <div v-else-if="error" class="review__error">
      <p role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
      <x-button size="small" text="다시 시도" @click="emit('retry')" />
    </div>
    <dl v-else-if="review" class="review__list hp-fs--sm">
      <dt>결과</dt>
      <dd>{{ review.result }}</dd>
      <template v-if="review.decidedAt">
        <dt>결정 일시</dt>
        <dd>{{ review.decidedAt }}</dd>
      </template>
      <dt>의견</dt>
      <dd class="review__comment">{{ review.comment }}</dd>
    </dl>
    <template #left-action>
      <RouterLink
        :to="{ name: 'publish-request-status', params: { publishRequestId } }"
        class="review__link hp-fs--sm"
      >
        공개 요청 자세히 보기
      </RouterLink>
    </template>
    <template #action>
      <x-button text="닫기" @click="open = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.review-trigger {
  display: contents;
}
.review__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.review__list {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  row-gap: var(--x-spacing-sm);
}
.review__list dt {
  color: var(--x-color-fg-secondary);
}
.review__comment {
  overflow-wrap: anywhere;
  white-space: pre-line;
}
.review__link {
  color: var(--x-color-fg-secondary);
  text-decoration: underline;
}
</style>
