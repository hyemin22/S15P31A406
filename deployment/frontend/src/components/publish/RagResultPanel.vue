<script setup lang="ts">
import { computed } from 'vue'
import type { RagResult } from '@/api/ragResult'
import { formatDateTime } from '@/lib/format'
import NoticeBox from '@/components/common/NoticeBox.vue'

/**
 * 공개 요청의 거버넌스 보안 검사 결과입니다(ADR 0047 결정 3). 승인 검토(APV-02)와 요청 현황(DEP-04)이 같이 씁니다.
 * FAIL이어도 공개 요청은 저장되고 승인자가 함께 판단하므로, 승인을 막지 않고 FAIL만 눈에 띄게 보여 줍니다.
 * AI가 만든 글이라 글자로만 보여 줍니다(v-html 금지).
 */
const props = defineProps<{
  /** null이면 보안 검사를 하지 않은 요청(RAG가 꺼진 서버나 지난 요청)입니다. */
  result: RagResult | null | undefined
}>()

const features = computed(() => props.result?.features ?? [])
const failed = computed(() => features.value.filter((feature) => feature.verdict === 'FAIL'))
const passCount = computed(
  () => features.value.filter((feature) => feature.verdict === 'PASS').length,
)
</script>

<template>
  <div class="rag-result" data-testid="rag-result">
    <p v-if="!result" class="x-fc--secondary hp-fs--sm">보안 검사를 하지 않은 요청입니다.</p>

    <template v-else>
      <NoticeBox v-if="result.status === 'FAIL'" tone="warning" data-testid="rag-result-fail">
        <p>보안 검사에서 확인이 필요한 기능이 있어 승인자가 함께 봅니다.</p>
      </NoticeBox>

      <p class="x-fc--secondary hp-fs--sm" data-testid="rag-result-note">
        AI가 회사 보안 문서를 근거로 만든 결과입니다. 공개 여부는 승인자가 정합니다. · 검사 시각
        {{ formatDateTime(result.checkedAt) }}
      </p>

      <p v-if="features.length === 0" class="hp-fw--medium">
        기획서에서 검사할 기능을 찾지 못했습니다.
      </p>

      <template v-else>
        <p v-if="failed.length === 0" class="hp-fw--medium">확인이 필요한 기능이 없습니다.</p>
        <ul v-else class="rag-result__features" aria-label="확인이 필요한 기능">
          <li
            v-for="(feature, index) in failed"
            :key="index"
            class="rag-result__feature"
            data-testid="rag-result-feature"
          >
            <p class="hp-fw--medium">{{ feature.name }}</p>
            <p v-if="feature.description" class="hp-pre">{{ feature.description }}</p>
            <p v-if="feature.suggestion" class="hp-pre">
              <span class="x-fc--secondary">수정 제안 </span>{{ feature.suggestion }}
            </p>
            <ul
              v-if="feature.citations.length > 0"
              class="rag-result__citations x-fc--secondary hp-fs--sm"
              aria-label="근거"
            >
              <li v-for="(citation, citationIndex) in feature.citations" :key="citationIndex">
                근거: {{ citation }}
              </li>
            </ul>
          </li>
        </ul>
        <p v-if="passCount > 0" class="x-fc--secondary hp-fs--sm">
          확인할 점이 없는 기능 {{ passCount }}개
        </p>
      </template>
    </template>
  </div>
</template>

<style scoped>
.rag-result {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.rag-result p {
  margin: 0;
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
  border-radius: var(--x-radius-lg);
}
.rag-result__citations {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
}
</style>
