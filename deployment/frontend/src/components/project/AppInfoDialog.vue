<script setup lang="ts">
import type { AppCategory } from '@/api/project'
import { APP_CATEGORY_LABELS } from '@/api/project'
import { formatDate } from '@/lib/format'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import AppThumbnail from '@/components/project/AppThumbnail.vue'

/** 「상세」·「앱 정보」 창에 보여 줄 앱. PROJ-01 카드와 PROJ-02 상세 어느 쪽으로도 채울 수 있습니다. */
export interface AppInfo {
  name: string
  category: AppCategory
  description: string | null
  owner: { name: string }
  thumbnailUrl: string | null
  /** 운영에 공개된 가장 최근 버전의 승인 일시. 줄 자체를 빼려면(확인용 앱 등) undefined로 둡니다. */
  lastPublishedAt?: string | null
}

defineProps<{
  /** 창을 닫아도 닫히는 동안 내용이 비지 않게 앞서 보여 준 앱을 그대로 넘깁니다. */
  app: AppInfo | null
}>()

const open = defineModel<boolean>('open', { required: true })
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent v-if="app" class="max-h-[85dvh] overflow-y-auto text-body sm:max-w-md">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">{{ app.name }}</DialogTitle>
        <DialogDescription class="text-caption">
          {{ APP_CATEGORY_LABELS[app.category] }}
        </DialogDescription>
      </DialogHeader>
      <AppThumbnail :url="app.thumbnailUrl" :name="app.name" />
      <dl class="grid grid-cols-[136px_minmax(0,1fr)] gap-y-2 text-caption">
        <dt class="text-muted-foreground">설명</dt>
        <dd class="break-all whitespace-pre-line">
          {{ app.description || '설명이 없습니다.' }}
        </dd>
        <dt class="text-muted-foreground">제작자</dt>
        <dd>{{ app.owner.name }}</dd>
        <template v-if="app.lastPublishedAt !== undefined">
          <dt class="text-muted-foreground">마지막 업데이트 일자</dt>
          <dd>{{ app.lastPublishedAt ? formatDate(app.lastPublishedAt) : '기록 없음' }}</dd>
        </template>
      </dl>
      <DialogFooter>
        <DialogClose as-child>
          <Button variant="outline">닫기</Button>
        </DialogClose>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
