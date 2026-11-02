<script setup lang="ts">
import type { AccessScope, AppCategory } from '@/api/project'
import { APP_CATEGORY_LABELS } from '@/api/project'
import { formatDate } from '@/lib/format'
import AccessScopeBadge from '@/components/project/AccessScopeBadge.vue'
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
  /** 운영 주소의 공개 범위. 배지를 빼려면(확인용 앱 등) undefined로 둡니다. */
  accessScope?: AccessScope
}

defineProps<{
  /** 창을 닫아도 닫히는 동안 내용이 비지 않게 앞서 보여 준 앱을 그대로 넘깁니다. */
  app: AppInfo | null
}>()

const open = defineModel<boolean>('open', { required: true })
</script>

<template>
  <x-modal v-model:open="open" :title="app?.name" size="small">
    <template v-if="app">
      <div class="app-info__badges">
        <x-badge color="neutral" size="small">{{ APP_CATEGORY_LABELS[app.category] }}</x-badge>
        <AccessScopeBadge v-if="app.accessScope" :scope="app.accessScope" size="small" />
      </div>
      <AppThumbnail :url="app.thumbnailUrl" :name="app.name" />
      <dl class="app-info hp-fs--sm">
        <dt>설명</dt>
        <dd class="hp-break hp-pre">{{ app.description || '설명이 없습니다.' }}</dd>
        <dt>제작자</dt>
        <dd>{{ app.owner.name }}</dd>
        <template v-if="app.lastPublishedAt !== undefined">
          <dt>마지막 업데이트 일자</dt>
          <dd>{{ app.lastPublishedAt ? formatDate(app.lastPublishedAt) : '기록 없음' }}</dd>
        </template>
      </dl>
    </template>
    <template #action>
      <x-button text="닫기" @click="open = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.app-info__badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-xs);
}
.app-info {
  display: grid;
  grid-template-columns: 136px minmax(0, 1fr);
  row-gap: var(--x-spacing-sm);
}
.app-info dt {
  color: var(--x-color-fg-secondary);
}
</style>
