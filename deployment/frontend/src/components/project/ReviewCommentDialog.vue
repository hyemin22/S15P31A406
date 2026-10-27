<script lang="ts">
/** 창에 보여 주는 공개 심사 판정 */
export interface ReviewComment {
  /** 심사 결과(승인, 보완 요청, 반려) */
  result: string
  /** 판정 일시('MM.DD HH:mm'). 값이 없으면 null입니다. */
  decidedAt: string | null
  comment: string
}

export const REVIEW_LABELS = {
  APPROVED: '승인',
  CHANGE_REQUIRED: '보완 요청',
  REJECTED: '반려',
} as const
</script>

<script setup lang="ts">
import { RouterLink } from 'vue-router'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'

/**
 * 승인자가 공개 요청을 심사하며 남긴 의견을 창으로 보여 줍니다. 앱 진행 단계와 대시보드가 함께 씁니다.
 * 창을 여는 버튼은 trigger 슬롯에 넣습니다. 의견을 열 때 받아 오면 그동안 [loading], 실패하면 [error]를 넘깁니다.
 */
defineProps<{
  review: ReviewComment | null
  loading?: boolean
  error?: string
  /** 있으면 창 아래에 공개 요청 현황 화면으로 가는 링크를 둡니다. */
  publishRequestId?: number | null
}>()

const emit = defineEmits<{
  'update:open': [open: boolean]
  /** 의견을 다시 받아 옵니다. */
  retry: []
}>()
</script>

<template>
  <Dialog @update:open="emit('update:open', $event)">
    <DialogTrigger as-child>
      <slot name="trigger" />
    </DialogTrigger>
    <DialogContent class="max-h-[85dvh] overflow-y-auto text-body sm:max-w-md">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">공개 심사 의견</DialogTitle>
        <DialogDescription class="text-caption">
          승인자가 공개 요청을 심사하며 남긴 의견입니다.
        </DialogDescription>
      </DialogHeader>
      <p v-if="loading" role="status" class="text-caption text-muted-foreground">
        의견을 불러오는 중입니다.
      </p>
      <div v-else-if="error" class="flex flex-col items-start gap-2">
        <p role="alert" class="text-caption text-danger">{{ error }}</p>
        <Button variant="outline" size="sm" @click="emit('retry')">다시 시도</Button>
      </div>
      <dl v-else-if="review" class="grid grid-cols-[96px_minmax(0,1fr)] gap-y-2 text-caption">
        <dt class="text-muted-foreground">결과</dt>
        <dd>{{ review.result }}</dd>
        <template v-if="review.decidedAt">
          <dt class="text-muted-foreground">결정 일시</dt>
          <dd>{{ review.decidedAt }}</dd>
        </template>
        <dt class="text-muted-foreground">의견</dt>
        <dd class="break-all whitespace-pre-line">{{ review.comment }}</dd>
      </dl>
      <DialogFooter class="sm:items-center">
        <RouterLink
          v-if="publishRequestId"
          :to="{ name: 'publish-request-status', params: { publishRequestId } }"
          class="self-center text-caption text-muted-foreground underline sm:mr-auto"
        >
          공개 요청 자세히 보기
        </RouterLink>
        <DialogClose as-child>
          <Button variant="outline">닫기</Button>
        </DialogClose>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
