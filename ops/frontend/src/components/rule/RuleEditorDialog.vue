<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { RuleDraftFile } from '@/api/rule'
import {
  composeRuleSource,
  emptyRuleFields,
  parseRuleSource,
  RULE_APP_TYPES,
  RULE_FOLDERS,
  RULE_SECTIONS,
  RULE_SEVERITIES,
  ruleIdOfPath,
  rulePath,
  type RuleFields,
  type RuleFolder,
} from '@/lib/ruleSource'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { Textarea } from '@/components/ui/textarea'

/**
 * 규칙 하나를 머리말 항목과 본문 절로 고치거나 새로 씁니다. 항목으로 읽을 수 없는 파일(올린 파일의 형식 오류 등)은 원문으로 고칩니다.
 * 형식의 최종 검증은 서버가 미리보기·발행 때 합니다.
 */
const props = defineProps<{
  /** 고칠 규칙. null이면 새 규칙입니다. */
  file: RuleDraftFile | null
  /** 바탕 묶음에 같은 ID 규칙이 있으면 그 version. 내용을 바꾸면 이보다 크게 올려야 합니다. */
  baseVersion: number | null
  /** 초안의 다른 규칙 ID(중복 확인, 새 ID 제안) */
  otherIds: string[]
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  save: [file: RuleDraftFile]
}>()

const SEVERITY_LABEL = { BLOCK: '차단(BLOCK)', WARN: '경고(WARN)', INFO: '안내(INFO)' } as const
const APP_TYPE_LABEL = { frontend: '정적 앱(frontend)', fullstack: '풀스택(fullstack)' } as const

const mode = ref<'fields' | 'source'>('fields')
const fields = ref<RuleFields>(emptyRuleFields(''))
const raw = ref('')
const rawFolder = ref<RuleFolder>('common')
const error = ref<string | null>(null)

function nextRuleId(): string {
  const numbers = props.otherIds.map((id) => Number(id.slice(2))).filter(Number.isInteger)
  const next = Math.max(0, ...numbers) + 1
  return `G-${String(Math.min(next, 99)).padStart(2, '0')}`
}

watch(open, (value) => {
  if (!value) return
  error.value = null
  if (!props.file) {
    fields.value = emptyRuleFields(nextRuleId())
    mode.value = 'fields'
    return
  }
  const folder = props.file.path.split('/')[0]
  rawFolder.value = RULE_FOLDERS.find((name) => name === folder) ?? 'common'
  raw.value = props.file.source
  const parsed = parseRuleSource(props.file.path, props.file.source)
  if (parsed) {
    fields.value = parsed
    mode.value = 'fields'
  } else {
    mode.value = 'source'
  }
})

const title = computed(() => (props.file ? `${ruleIdOfPath(props.file.path)} 고치기` : '새 규칙'))

function switchMode(value: string | number) {
  error.value = null
  if (value === 'source' && mode.value === 'fields') {
    raw.value = composeRuleSource(fields.value)
    rawFolder.value = fields.value.folder
    mode.value = 'source'
  } else if (value === 'fields' && mode.value === 'source') {
    const parsed = parseRuleSource(`${rawFolder.value}/x.md`, raw.value)
    if (!parsed) {
      error.value = '원문의 머리말이나 절을 알아볼 수 없어 항목으로 바꿀 수 없습니다.'
      return
    }
    fields.value = parsed
    mode.value = 'fields'
  }
}

function toggleAppType(type: (typeof RULE_APP_TYPES)[number]) {
  const types = fields.value.appTypes
  fields.value.appTypes = types.includes(type)
    ? types.filter((value) => value !== type)
    : RULE_APP_TYPES.filter((value) => value === type || types.includes(value))
}

/** 머리말 항목을 확인하고, 바탕 규칙의 내용을 바꿨는데 version을 올리지 않았으면 올립니다. */
function fromFields(): RuleDraftFile | null {
  const value = fields.value
  if (!/^G-\d{2}$/.test(value.id)) return fail('ID는 G- 뒤에 두 자리 숫자입니다(예: G-11).')
  if (!value.title.trim() || !value.summary.trim()) return fail('제목과 요약을 적어 주세요.')
  if (!value.appTypes.length) return fail('적용 앱을 하나 이상 고르세요.')
  const empty = RULE_SECTIONS.find((name) => !value.sections[name].trim())
  if (empty) return fail(`「${empty}」 절을 적어 주세요.`)
  // 항목이 그대로면 원문도 그대로 둡니다. 다시 합친 원문의 줄바꿈 차이만으로 바뀐 규칙이 되지 않게 합니다.
  const before = props.file ? parseRuleSource(props.file.path, props.file.source) : null
  if (props.file && before && sameContent(before, value) && before.version === value.version) {
    return props.file
  }
  let source = composeRuleSource(value)
  if (props.baseVersion !== null && value.version <= props.baseVersion) {
    value.version = props.baseVersion + 1
    source = composeRuleSource(value)
  }
  return { path: rulePath(value), source }
}

function sameContent(a: RuleFields, b: RuleFields): boolean {
  return JSON.stringify({ ...a, version: 0 }) === JSON.stringify({ ...b, version: 0 })
}

function fromSource(): RuleDraftFile | null {
  const id = raw.value.match(/^id:\s*(\S+)\s*$/m)?.[1]
  if (!id || !/^G-\d{2}$/.test(id)) return fail('머리말의 id(G-xx)를 찾을 수 없습니다.')
  return { path: `${rawFolder.value}/${id}.md`, source: raw.value }
}

function fail(message: string): null {
  error.value = message
  return null
}

function save() {
  error.value = null
  const file = mode.value === 'fields' ? fromFields() : fromSource()
  if (!file) return
  const id = ruleIdOfPath(file.path)
  if (props.otherIds.includes(id)) {
    fail(`${id}는 초안에 이미 있습니다. 다른 ID를 쓰세요.`)
    return
  }
  emit('save', file)
  open.value = false
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="max-h-[90vh] overflow-y-auto sm:max-w-[860px]">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">{{ title }}</DialogTitle>
        <DialogDescription>
          AI가 get_rules·get_rule로 그대로 받는 내용입니다. 검사가 위반을 찾는 방법(정규식, 검사
          대상 파일, 기준값)과 실제 비밀값·사내 주소는 적지 않습니다.
        </DialogDescription>
      </DialogHeader>

      <Tabs :model-value="mode" @update:model-value="switchMode">
        <TabsList>
          <TabsTrigger value="fields">항목으로 고치기</TabsTrigger>
          <TabsTrigger value="source">원문으로 고치기</TabsTrigger>
        </TabsList>

        <TabsContent value="fields" class="flex flex-col gap-4 pt-2">
          <div class="grid gap-3 sm:grid-cols-[140px_120px_minmax(0,1fr)]">
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">폴더</span>
              <Select v-model="fields.folder">
                <SelectTrigger aria-label="폴더"><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem v-for="folder in RULE_FOLDERS" :key="folder" :value="folder">
                    {{ folder }}
                  </SelectItem>
                </SelectContent>
              </Select>
            </label>
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">ID</span>
              <Input v-model="fields.id" aria-label="ID" :disabled="file !== null" />
            </label>
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">제목</span>
              <Input v-model="fields.title" aria-label="제목" />
            </label>
          </div>
          <div class="grid gap-3 sm:grid-cols-[120px_160px_minmax(0,1fr)_160px]">
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">version</span>
              <Input v-model.number="fields.version" type="number" min="1" aria-label="version" />
            </label>
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">등급</span>
              <Select v-model="fields.severity">
                <SelectTrigger aria-label="등급"><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem v-for="severity in RULE_SEVERITIES" :key="severity" :value="severity">
                    {{ SEVERITY_LABEL[severity] }}
                  </SelectItem>
                </SelectContent>
              </Select>
            </label>
            <div class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">적용 앱</span>
              <div class="flex gap-2">
                <Button
                  v-for="type in RULE_APP_TYPES"
                  :key="type"
                  type="button"
                  variant="outline"
                  :aria-pressed="fields.appTypes.includes(type)"
                  :class="cn(fields.appTypes.includes(type) && 'ring-2 ring-brand')"
                  @click="toggleAppType(type)"
                >
                  {{ APP_TYPE_LABEL[type] }}
                </Button>
              </div>
            </div>
            <label class="flex flex-col gap-1.5">
              <span class="text-caption font-medium">AI 자동 수정</span>
              <Select
                :model-value="String(fields.autoFixAllowed)"
                @update:model-value="(value) => (fields.autoFixAllowed = value === 'true')"
              >
                <SelectTrigger aria-label="AI 자동 수정"><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="false">묻고 고침</SelectItem>
                  <SelectItem value="true">묻지 않고 고침</SelectItem>
                </SelectContent>
              </Select>
            </label>
          </div>
          <p v-if="baseVersion !== null" class="text-caption text-muted-foreground">
            지금 발행된 version은 {{ baseVersion }}입니다. 내용을 바꾸면 저장할 때
            {{ baseVersion + 1 }} 이상으로 올립니다.
          </p>
          <label class="flex flex-col gap-1.5">
            <span class="text-caption font-medium">요약 (get_rules 목록에 보임)</span>
            <Textarea v-model="fields.summary" rows="2" aria-label="요약" />
          </label>
          <label v-for="name in RULE_SECTIONS" :key="name" class="flex flex-col gap-1.5">
            <span class="text-caption font-medium">## {{ name }}</span>
            <Textarea
              v-model="fields.sections[name]"
              rows="4"
              class="font-mono"
              :aria-label="name"
            />
          </label>
        </TabsContent>

        <TabsContent value="source" class="flex flex-col gap-3 pt-2">
          <label class="flex w-40 flex-col gap-1.5">
            <span class="text-caption font-medium">폴더</span>
            <Select v-model="rawFolder">
              <SelectTrigger aria-label="원문 폴더"><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem v-for="folder in RULE_FOLDERS" :key="folder" :value="folder">
                  {{ folder }}
                </SelectItem>
              </SelectContent>
            </Select>
          </label>
          <Textarea v-model="raw" rows="24" class="font-mono" aria-label="규칙 원문" />
        </TabsContent>
      </Tabs>

      <p v-if="error" class="text-danger" role="alert">{{ error }}</p>
      <DialogFooter>
        <Button variant="secondary" @click="open = false">취소</Button>
        <Button @click="save">초안에 저장</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
