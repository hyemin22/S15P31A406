<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { FilePenIcon, Trash2Icon, Undo2Icon } from '@lucide/vue'
import type { RuleBundle } from '@/api/rule'
import { formatDate, formatHourMinute } from '@/lib/format'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import { cn } from '@/lib/utils'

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
  <Dialog v-model:open="open">
    <DialogContent class="max-h-[90vh] overflow-y-auto sm:max-w-[1000px]">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">
          {{ bundle?.policySetVersion }}
          <StatusBadge v-if="bundle?.current" tone="success" class="ml-2">적용 중</StatusBadge>
        </DialogTitle>
        <DialogDescription v-if="bundle">
          검사 버전 {{ bundle.checkRef }} · 바탕 {{ bundle.basedOn ?? 'Git 원본' }} · 발행
          <template v-if="bundle.publishedAt">
            {{ formatDate(bundle.publishedAt) }} {{ formatHourMinute(bundle.publishedAt) }}
          </template>
          <template v-else>기록 없음</template>
          <template v-if="bundle.publishedBy">
            · {{ bundle.publishedBy.name ?? `회원 ${bundle.publishedBy.memberId}` }}
          </template>
        </DialogDescription>
      </DialogHeader>

      <template v-if="bundle">
        <section
          v-if="!bundle.current && current"
          class="flex flex-col gap-2"
          aria-label="현재 버전과 다른 점"
        >
          <h4 class="font-bold">현재 버전({{ current.policySetVersion }})과 다른 점</h4>
          <ul class="flex flex-wrap gap-2">
            <li v-for="diff in diffs" :key="diff.ruleId + diff.label">
              <StatusBadge :tone="diff.tone">{{ diff.ruleId }} {{ diff.label }}</StatusBadge>
            </li>
            <li v-if="!diffs.length" class="text-muted-foreground">현재 버전과 규칙이 같습니다.</li>
          </ul>
        </section>

        <div class="grid gap-4 md:grid-cols-[280px_minmax(0,1fr)]">
          <ul class="flex flex-col gap-1.5" aria-label="규칙 목록">
            <li v-for="rule in bundle.rules" :key="rule.ruleId">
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
                  {{ rule.path }} · {{ rule.autoChecked ? '자동 검사' : 'AI 안내만' }}
                </span>
              </Button>
            </li>
          </ul>

          <article v-if="selected" class="flex flex-col gap-2" aria-label="규칙 원문">
            <header class="flex flex-col gap-1">
              <h4 class="text-card-title font-bold">{{ selected.ruleId }} {{ selected.title }}</h4>
              <p class="text-caption text-muted-foreground">
                version {{ selected.ruleVersion }} · {{ selected.severity }} ·
                {{ selected.appTypes.join(', ') }} · {{ selected.path }}
              </p>
            </header>
            <pre
              class="max-h-[60vh] overflow-auto rounded-lg bg-muted p-3 text-caption whitespace-pre-wrap"
              >{{ selected.source }}</pre>
          </article>
        </div>
      </template>

      <DialogFooter class="flex-wrap">
        <Button variant="secondary" @click="open = false">닫기</Button>
        <Button v-if="bundle && !bundle.current" variant="destructive" @click="emit('delete')">
          <Trash2Icon aria-hidden="true" />
          버전 삭제
        </Button>
        <Button v-if="bundle && !bundle.current" variant="outline" @click="emit('rollback')">
          <Undo2Icon aria-hidden="true" />
          이 버전으로 롤백
        </Button>
        <Button v-if="bundle" @click="emit('draft')">
          <FilePenIcon aria-hidden="true" />
          이 버전으로 초안 만들기
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
