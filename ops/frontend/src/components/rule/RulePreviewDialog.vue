<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { RuleAppType, RuleChangeType, RulePreview } from '@/api/rule'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Tabs, TabsList, TabsTrigger } from '@/components/ui/tabs'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import RuleMarkdown from '@/components/rule/RuleMarkdown.vue'
import { cn } from '@/lib/utils'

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

function selectAppType(value: string | number) {
  if (value === 'frontend' || value === 'fullstack') appType.value = value
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="max-h-[90vh] overflow-y-auto sm:max-w-[1000px]">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">AI가 받을 규칙 미리보기</DialogTitle>
        <DialogDescription v-if="preview">
          발행하면 {{ preview.policySetVersion }}이 되고, 다음 배포 요청부터 Jenkins는 검사 버전
          {{ preview.checkRef }}로 판정합니다.
        </DialogDescription>
      </DialogHeader>

      <template v-if="preview">
        <section class="flex flex-col gap-2" aria-label="바뀐 점">
          <h4 class="font-bold">바뀐 점</h4>
          <ul class="flex flex-wrap gap-2">
            <li v-for="change in preview.changes" :key="change.ruleId">
              <StatusBadge :tone="CHANGE[change.type].tone">
                {{ change.ruleId }} {{ CHANGE[change.type].label }}
              </StatusBadge>
            </li>
            <li v-for="move in moves" :key="move.to">
              <StatusBadge tone="warning">폴더 옮김 {{ move.from }} → {{ move.to }}</StatusBadge>
            </li>
            <li v-if="!preview.changes.length && !moves.length" class="text-muted-foreground">
              규칙은 그대로입니다.
            </li>
          </ul>
          <ul
            v-if="preview.warnings.length"
            class="flex flex-col gap-1 rounded-lg bg-warning-soft p-3 text-warning-soft-foreground"
            aria-label="주의할 점"
          >
            <li v-for="warning in preview.warnings" :key="warning">{{ warning }}</li>
          </ul>
        </section>

        <Tabs :model-value="appType" @update:model-value="selectAppType">
          <TabsList>
            <TabsTrigger value="frontend">정적 앱(frontend)</TabsTrigger>
            <TabsTrigger value="fullstack">풀스택(fullstack)</TabsTrigger>
          </TabsList>
        </Tabs>

        <div class="grid gap-4 md:grid-cols-[320px_minmax(0,1fr)]">
          <ul class="flex flex-col gap-1.5" aria-label="get_rules 목록">
            <li v-for="rule in list?.rules ?? []" :key="rule.ruleId">
              <Button
                variant="outline"
                :aria-pressed="selectedId === rule.ruleId"
                :class="
                  cn(
                    'h-auto w-full flex-col items-start gap-1 py-2 text-left whitespace-normal',
                    selectedId === rule.ruleId && 'ring-2 ring-brand',
                  )
                "
                @click="selectedId = rule.ruleId"
              >
                <span class="font-bold">{{ rule.ruleId }} {{ rule.title }}</span>
                <span class="text-caption text-muted-foreground">
                  {{ rule.severity }} ·
                  {{ preview.autoCheckedRuleIds.includes(rule.ruleId) ? '자동 검사' : 'AI 안내만' }}
                </span>
                <span class="text-caption font-normal">{{ rule.summary }}</span>
              </Button>
            </li>
          </ul>

          <article v-if="selected" class="flex flex-col gap-4" aria-label="get_rule 상세">
            <header class="flex flex-col gap-1">
              <h4 class="text-card-title font-bold">{{ selected.ruleId }} {{ selected.title }}</h4>
              <p class="text-caption text-muted-foreground">
                version {{ selected.ruleVersion }} · {{ selected.severity }} ·
                {{ selected.appTypes.join(', ') }} · AI 자동 수정
                {{ selected.remediation.autoFixAllowed ? '허용' : '묻고 고침' }}
              </p>
            </header>
            <RuleMarkdown :source="selected.text" />
            <div class="grid gap-3 lg:grid-cols-2">
              <div class="flex flex-col gap-1.5">
                <span class="font-bold">지키는 예시</span>
                <RuleMarkdown :source="selected.examples.valid" />
              </div>
              <div class="flex flex-col gap-1.5">
                <span class="font-bold">어기는 예시</span>
                <RuleMarkdown :source="selected.examples.invalid" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <span class="font-bold">고치는 방법</span>
              <RuleMarkdown :source="selected.remediation.message" />
            </div>
          </article>
        </div>

        <div class="flex flex-col gap-2">
          <Button variant="ghost" class="self-start" @click="showJson = !showJson">
            {{ showJson ? 'JSON 닫기' : 'AI가 받는 JSON 보기' }}
          </Button>
          <pre
            v-if="showJson"
            class="max-h-96 overflow-auto rounded-lg bg-muted p-3 text-caption"
            aria-label="AI가 받는 JSON"
            >{{ JSON.stringify({ get_rules: list, get_rule: selected }, null, 2) }}</pre>
        </div>
      </template>

      <DialogFooter>
        <Button variant="secondary" @click="open = false">닫기</Button>
        <Button :disabled="!canPublish || publishing" @click="emit('publish')">
          {{ publishing ? '발행 중…' : '이대로 발행' }}
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
