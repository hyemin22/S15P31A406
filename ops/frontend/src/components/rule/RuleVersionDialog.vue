<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { RuleBundle } from '@/api/rule'
import { formatDate, formatHourMinute } from '@/lib/format'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

/** 올린 묶음 하나를 읽기 전용으로 보여 주고, 지금 적용 중인 묶음과 다른 점을 알려 줍니다. */
const props = defineProps<{
  bundle: RuleBundle | null
  /** 지금 적용 중인 묶음. 보는 묶음이 현재 버전이면 비교하지 않습니다. */
  current: RuleBundle | null
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  rollback: []
  delete: []
  draft: []
}>()

interface RuleDiff {
  ruleId: string
  label: string
  tone: StatusTone
}

const selectedId = ref<string | null>(null)
const selected = computed(
  () => props.bundle?.rules.find((rule) => rule.ruleId === selectedId.value) ?? null,
)

const diffs = computed<RuleDiff[]>(() => {
  const bundle = props.bundle
  const current = props.current
  if (!bundle || !current || bundle.current) return []
  const now = new Map(current.rules.map((rule) => [rule.ruleId, rule]))
  const here = new Set(bundle.rules.map((rule) => rule.ruleId))
  const result: RuleDiff[] = []
  for (const rule of bundle.rules) {
    const other = now.get(rule.ruleId)
    if (!other) {
      result.push({ ruleId: rule.ruleId, label: '현재 버전에 없음', tone: 'info' })
      continue
    }
    if (other.source !== rule.source) {
      result.push({
        ruleId: rule.ruleId,
        label: `내용 다름(version ${rule.ruleVersion}, 현재 ${other.ruleVersion})`,
        tone: 'warning',
      })
    }
    if (other.path !== rule.path) {
      result.push({ ruleId: rule.ruleId, label: `폴더 다름(현재 ${other.path})`, tone: 'warning' })
    }
  }
  for (const rule of current.rules) {
    if (!here.has(rule.ruleId)) {
      result.push({ ruleId: rule.ruleId, label: '이 버전에 없음', tone: 'danger' })
    }
  }
  return result.sort((a, b) => a.ruleId.localeCompare(b.ruleId))
})

watch(
  () => props.bundle,
  (bundle) => {
    selectedId.value = bundle?.rules[0]?.ruleId ?? null
  },
  { immediate: true },
)
</script>

<template>
  <x-modal v-model:open="open" size="xlarge">
    <template #title>
      {{ bundle?.policySetVersion }}
      <StatusBadge v-if="bundle?.current" tone="success">적용 중</StatusBadge>
    </template>

    <p v-if="bundle" class="x-fc--secondary">
      검사 버전 {{ bundle.checkRef }} · 바탕 {{ bundle.basedOn ?? 'Git 원본' }} · 발행
      <template v-if="bundle.publishedAt">
        {{ formatDate(bundle.publishedAt) }} {{ formatHourMinute(bundle.publishedAt) }}
      </template>
      <template v-else>기록 없음</template>
      <template v-if="bundle.publishedBy">
        · {{ bundle.publishedBy.name ?? `회원 ${bundle.publishedBy.memberId}` }}
      </template>
    </p>

    <template v-if="bundle">
      <section
        v-if="!bundle.current && current"
        class="rule-version__section"
        aria-label="현재 버전과 다른 점"
      >
        <x-header size="h5" as="h4">현재 버전({{ current.policySetVersion }})과 다른 점</x-header>
        <ul class="rule-version__badges">
          <li v-for="diff in diffs" :key="diff.ruleId + diff.label">
            <StatusBadge :tone="diff.tone">{{ diff.ruleId }} {{ diff.label }}</StatusBadge>
          </li>
          <li v-if="!diffs.length" class="x-fc--secondary">현재 버전과 규칙이 같습니다.</li>
        </ul>
      </section>

      <div class="rule-version__grid">
        <ul class="rule-version__list" aria-label="규칙 목록">
          <li v-for="rule in bundle.rules" :key="rule.ruleId">
            <button
              type="button"
              class="rule-version__pick"
              :class="{ 'rule-version__pick--selected': selectedId === rule.ruleId }"
              :aria-pressed="selectedId === rule.ruleId"
              @click="selectedId = rule.ruleId"
            >
              <span class="hp-fw--bold">{{ rule.ruleId }} {{ rule.title }}</span>
              <span class="hp-fs--sm x-fc--secondary">
                {{ rule.path }} · {{ rule.autoChecked ? '자동 검사' : 'AI 안내만' }}
              </span>
            </button>
          </li>
        </ul>

        <article v-if="selected" class="rule-version__article" aria-label="규칙 원문">
          <x-header
            size="h4"
            as="h4"
            :subtext="`version ${selected.ruleVersion} · ${selected.severity} · ${selected.appTypes.join(', ')} · ${selected.path}`"
          >
            {{ selected.ruleId }} {{ selected.title }}
          </x-header>
          <pre class="rule-version__source">{{ selected.source }}</pre>
        </article>
      </div>
    </template>

    <template #action>
      <x-button text="닫기" @click="open = false" />
      <x-button
        v-if="bundle && !bundle.current"
        color="error"
        icon="trash-01"
        text="버전 삭제"
        @click="emit('delete')"
      />
      <x-button
        v-if="bundle && !bundle.current"
        icon="reverse-left"
        text="이 버전으로 롤백"
        @click="emit('rollback')"
      />
      <x-button
        v-if="bundle"
        shape="solid"
        color="primary"
        icon="edit-04"
        text="이 버전으로 초안 만들기"
        @click="emit('draft')"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.rule-version__section {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.rule-version__badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm);
}
.rule-version__grid {
  display: grid;
  gap: var(--x-spacing-lg);
}
.rule-version__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.rule-version__pick {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-2xs);
  width: 100%;
  padding: var(--x-spacing-sm) var(--x-spacing-md);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  text-align: left;
  cursor: pointer;
}
.rule-version__pick:hover {
  border-color: var(--x-color-border-primary);
}
.rule-version__pick--selected {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-selected);
}
.rule-version__article {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.rule-version__source {
  max-height: 60vh;
  margin: 0;
  overflow: auto;
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-tertiary);
  font-size: 12px;
  white-space: pre-wrap;
}
@media (min-width: 768px) {
  .rule-version__grid {
    grid-template-columns: 280px minmax(0, 1fr);
  }
}
</style>
