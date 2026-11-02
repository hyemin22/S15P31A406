<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { RuleAppType, RuleChangeType, RulePreview } from '@/api/rule'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import RuleMarkdown from '@/components/rule/RuleMarkdown.vue'

/** 발행하면 AI가 get_rules·get_rule로 받을 모양을 앱 형태별로 보여 줍니다. 미리보기는 저장하지 않습니다. */
const props = defineProps<{
  preview: RulePreview | null
  publishing: boolean
  canPublish: boolean
  /** 바탕 묶음과 폴더가 달라진 규칙. 서버의 바뀐 점에는 폴더 이동이 없습니다. */
  moves: { from: string; to: string }[]
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  publish: []
}>()

const CHANGE: Record<RuleChangeType, { label: string; tone: StatusTone }> = {
  ADDED: { label: '새 규칙', tone: 'info' },
  MODIFIED: { label: '바뀜', tone: 'warning' },
  DELETED: { label: '삭제', tone: 'danger' },
}

const APP_TYPES: { value: RuleAppType; label: string }[] = [
  { value: 'frontend', label: '정적 앱(frontend)' },
  { value: 'fullstack', label: '풀스택(fullstack)' },
]

const appType = ref<RuleAppType>('frontend')
const selectedId = ref<string | null>(null)
const showJson = ref(false)

const list = computed(() => props.preview?.getRules[appType.value])
const selected = computed(
  () => props.preview?.rules.find((rule) => rule.ruleId === selectedId.value) ?? null,
)

watch(
  () => [props.preview, appType.value] as const,
  () => {
    if (!list.value?.rules.some((rule) => rule.ruleId === selectedId.value)) {
      selectedId.value = list.value?.rules[0]?.ruleId ?? null
    }
  },
  { immediate: true },
)

function selectAppType(value: string | number | undefined) {
  if (value === 'frontend' || value === 'fullstack') appType.value = value
}
</script>

<template>
  <x-modal v-model:open="open" size="xlarge" title="AI가 받을 규칙 미리보기">
    <p v-if="preview" class="x-fc--secondary">
      발행하면 {{ preview.policySetVersion }}이 되고, 다음 배포 요청부터 Jenkins는 검사 버전
      {{ preview.checkRef }}로 판정합니다. 자동 검사:
      {{ preview.autoCheckedRuleIds.join(', ') || '없음(모두 AI 안내만)' }}
    </p>

    <template v-if="preview">
      <section class="rule-preview__section" aria-label="바뀐 점">
        <x-header size="h5" as="h4">바뀐 점</x-header>
        <ul class="rule-preview__badges">
          <li v-for="change in preview.changes" :key="change.ruleId">
            <StatusBadge :tone="CHANGE[change.type].tone">
              {{ change.ruleId }} {{ CHANGE[change.type].label }}
            </StatusBadge>
          </li>
          <li v-for="change in preview.autoCheckChanges" :key="`auto-${change.ruleId}`">
            <StatusBadge :tone="change.autoChecked ? 'success' : 'neutral'">
              {{ change.ruleId }} 자동 검사 {{ change.autoChecked ? '켬' : '끔' }}
            </StatusBadge>
          </li>
          <li v-for="move in moves" :key="move.to">
            <StatusBadge tone="warning">폴더 옮김 {{ move.from }} → {{ move.to }}</StatusBadge>
          </li>
          <li
            v-if="!preview.changes.length && !preview.autoCheckChanges.length && !moves.length"
            class="x-fc--secondary"
          >
            규칙은 그대로입니다.
          </li>
        </ul>
        <ul v-if="preview.warnings.length" class="rule-preview__warnings" aria-label="주의할 점">
          <li v-for="warning in preview.warnings" :key="warning">{{ warning }}</li>
        </ul>
      </section>

      <x-tab-box :current-tab="appType" @update:current-tab="selectAppType">
        <x-tab v-for="type in APP_TYPES" :key="type.value" :value="type.value" :label="type.label">
          <div class="rule-preview__grid">
            <ul class="rule-preview__list" aria-label="get_rules 목록">
              <li v-for="rule in list?.rules ?? []" :key="rule.ruleId">
                <button
                  type="button"
                  class="rule-preview__pick"
                  :class="{ 'rule-preview__pick--selected': selectedId === rule.ruleId }"
                  :aria-pressed="selectedId === rule.ruleId"
                  @click="selectedId = rule.ruleId"
                >
                  <span class="hp-fw--bold">{{ rule.ruleId }} {{ rule.title }}</span>
                  <span class="hp-fs--sm x-fc--secondary">
                    {{ rule.severity }} ·
                    {{
                      preview.autoCheckedRuleIds.includes(rule.ruleId) ? '자동 검사' : 'AI 안내만'
                    }}
                  </span>
                  <span class="hp-fs--sm">{{ rule.summary }}</span>
                </button>
              </li>
            </ul>

            <article v-if="selected" class="rule-preview__article" aria-label="get_rule 상세">
              <x-header
                size="h4"
                as="h4"
                :subtext="`version ${selected.ruleVersion} · ${selected.severity} · ${selected.appTypes.join(', ')} · AI 자동 수정 ${selected.remediation.autoFixAllowed ? '허용' : '묻고 고침'}`"
              >
                {{ selected.ruleId }} {{ selected.title }}
              </x-header>
              <RuleMarkdown :source="selected.text" />
              <div class="rule-preview__examples">
                <div class="rule-preview__block">
                  <span class="hp-fw--bold">지키는 예시</span>
                  <RuleMarkdown :source="selected.examples.valid" />
                </div>
                <div class="rule-preview__block">
                  <span class="hp-fw--bold">어기는 예시</span>
                  <RuleMarkdown :source="selected.examples.invalid" />
                </div>
              </div>
              <div class="rule-preview__block">
                <span class="hp-fw--bold">고치는 방법</span>
                <RuleMarkdown :source="selected.remediation.message" />
              </div>
            </article>
          </div>
        </x-tab>
      </x-tab-box>

      <div class="rule-preview__block">
        <x-button
          class="hp-fit"
          shape="borderless"
          :text="showJson ? 'JSON 닫기' : 'AI가 받는 JSON 보기'"
          @click="showJson = !showJson"
        />
        <pre v-if="showJson" class="rule-preview__json" aria-label="AI가 받는 JSON">{{
          JSON.stringify({ get_rules: list, get_rule: selected }, null, 2)
        }}</pre>
      </div>
    </template>

    <template #action>
      <x-button text="닫기" @click="open = false" />
      <x-button
        shape="solid"
        color="primary"
        :text="publishing ? '발행 중…' : '이대로 발행'"
        :disabled="!canPublish || publishing"
        @click="emit('publish')"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.rule-preview__section,
.rule-preview__block {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.rule-preview__badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm);
}
.rule-preview__warnings {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-warning-tint);
  color: var(--x-color-badge-warning-fg);
}
.rule-preview__grid {
  display: grid;
  gap: var(--x-spacing-lg);
}
.rule-preview__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.rule-preview__pick {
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
.rule-preview__pick:hover {
  border-color: var(--x-color-border-primary);
}
.rule-preview__pick--selected {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-selected);
}
.rule-preview__article {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
  min-width: 0;
}
.rule-preview__examples {
  display: grid;
  gap: var(--x-spacing-md);
}
.rule-preview__json {
  max-height: 384px;
  margin: 0;
  overflow: auto;
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-tertiary);
  font-size: 12px;
}
@media (min-width: 768px) {
  .rule-preview__grid {
    grid-template-columns: 320px minmax(0, 1fr);
  }
}
@media (min-width: 1024px) {
  .rule-preview__examples {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
