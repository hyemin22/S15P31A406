<script setup lang="ts">
import { computed } from 'vue'
import type { RagResult } from '@/api/publishRequest'
import { formatDateTime } from '@/lib/format'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'

const props = defineProps<{
  /** 꺼져 있었거나 이 기능 전의 요청은 null */
  result: RagResult | null | undefined
  /** 결과가 없어 승인할 수 없는 요청(RAG가 켜졌는데 결과가 없음)이면 true */
  missing: boolean
  pending: boolean
  rescanning?: boolean
}>()

defineEmits<{ rescan: [] }>()

/**
 * 공개 요청 때 거버넌스 RAG가 공개할 버전의 기획서(PLAN.md)를 회사 보안 문서 기준으로 검사한 결과(ADR 0047 결정 3).
 * FAIL이어도 공개 요청은 접수되므로, 확인이 필요한 기능을 빨간 안내 상자와 함께 근거·수정 제안까지 보여 줍니다.
 * 판정 문구는 LLM이 쓴 자료라 글자로만 보여 줍니다.
 */
const failed = computed(() => props.result?.features.filter((f) => f.verdict === 'FAIL') ?? [])
const passed = computed(() => props.result?.features.filter((f) => f.verdict === 'PASS') ?? [])
</script>

<template>
  <SectionCard title="거버넌스 보안 검사" data-testid="rag-result">
    <template #actions>
      <StatusBadge v-if="result?.status === 'FAIL'" tone="danger">확인 필요</StatusBadge>
      <StatusBadge v-else-if="result" tone="success">통과</StatusBadge>
      <StatusBadge v-else-if="missing" tone="warning">결과 없음</StatusBadge>
    </template>

    <template v-if="!result">
      <template v-if="missing">
        <NoticeBox tone="warning" title="기획서 보안 검사 결과가 없습니다">
          <p class="hp-fs--sm">
            보안 검사를 켜기 전에 들어온 요청입니다. 다시 검사하면 공개할 버전의 기획서(PLAN.md)를
            판정해 결과를 남깁니다(최대 1분).
          </p>
        </NoticeBox>
        <x-box v-if="pending" auto-layout="row" justify="start">
          <x-button
            size="small"
            icon="refresh-cw-01"
            text="보안 검사 다시 하기"
            :disabled="rescanning"
            @click="$emit('rescan')"
          />
        </x-box>
      </template>
      <p v-else class="rag-result__muted">
        기획서 보안 검사 결과가 없습니다(보안 검사가 꺼져 있었거나 이 기능 전의 요청).
      </p>
    </template>

    <template v-else>
      <NoticeBox
        v-if="failed.length > 0"
        tone="error"
        :title="`승인 전에 확인이 필요한 기능 ${failed.length}개`"
        data-testid="rag-fail-notice"
      >
        <p class="hp-fs--sm">
          회사 보안 문서에 비춰 확인이 필요하다고 판정했습니다. 법률 검토나 동의서가 필요하면 보완
          요청으로 돌려보내 주세요. 문제가 없다고 판단하면 승인할 수 있습니다.
        </p>
      </NoticeBox>
      <p v-else class="rag-result__muted hp-fs--sm">확인이 필요한 기능이 없습니다.</p>

      <ul v-if="failed.length > 0" class="rag-result__features" aria-label="확인이 필요한 기능">
        <li v-for="feature in failed" :key="feature.name" class="rag-result__feature">
          <p class="hp-fw--medium">{{ feature.name }}</p>
          <p class="hp-pre hp-fs--sm">{{ feature.description }}</p>
          <p v-if="feature.suggestion" class="hp-pre hp-fs--sm">
            <span class="rag-result__label">수정 제안</span> {{ feature.suggestion }}
          </p>
          <div v-if="feature.citations.length > 0" class="hp-fs--sm">
            <span class="rag-result__label">근거</span>
            <ul class="rag-result__citations">
              <li v-for="citation in feature.citations" :key="citation">{{ citation }}</li>
            </ul>
          </div>
        </li>
      </ul>

      <p v-if="passed.length > 0" class="rag-result__muted hp-fs--sm">
        통과한 기능: {{ passed.map((feature) => feature.name).join(', ') }}
      </p>
      <p class="rag-result__muted hp-fs--sm">
        {{ formatDateTime(result.checkedAt) }} 검사 · 커밋 {{ result.commitSha.slice(0, 8) }}
      </p>
    </template>
  </SectionCard>
</template>

<style scoped>
.rag-result__muted {
  color: var(--x-color-fg-secondary);
}
.rag-result__features {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.rag-result__feature {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-left: var(--x-border-width-xl) solid var(--x-color-fg-error);
  border-radius: var(--x-radius-md);
}
.rag-result__label {
  color: var(--x-color-fg-secondary);
  font-weight: 600;
}
.rag-result__citations {
  padding-left: var(--x-spacing-xl);
  list-style: disc;
  color: var(--x-color-fg-secondary);
}
</style>
