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
  type RuleSeverity,
} from '@/lib/ruleSource'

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
const FOLDER_ITEMS = RULE_FOLDERS.map((folder) => ({ value: folder, text: folder }))
const SEVERITY_ITEMS = RULE_SEVERITIES.map((severity) => ({
  value: severity,
  text: SEVERITY_LABEL[severity],
}))
const AUTO_FIX_ITEMS = [
  { value: false, text: '묻고 고침' },
  { value: true, text: '묻지 않고 고침' },
]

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

/** 탭 전환은 switchMode가 정합니다. 원문을 항목으로 읽을 수 없으면 원문 탭에 머뭅니다. */
function onTabChange(next: string | number): false {
  switchMode(next)
  return false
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
  <x-modal v-model:open="open" size="large" :title="title">
    <p class="x-fc--secondary">
      AI가 get_rules·get_rule로 그대로 받는 내용입니다. 검사가 위반을 찾는 방법(정규식, 검사 대상
      파일, 기준값)과 실제 비밀값·사내 주소는 적지 않습니다.
    </p>

    <x-tab-box :current-tab="mode" :on-tab-change="onTabChange">
      <x-tab value="fields" label="항목으로 고치기">
        <div class="rule-editor__panel">
          <x-form>
            <x-form-item label="폴더">
              <x-dropdown
                :items="FOLDER_ITEMS"
                :model-value="fields.folder"
                aria-label="폴더"
                @update:model-value="(value: unknown) => (fields.folder = value as RuleFolder)"
              />
            </x-form-item>
            <x-form-item label="ID">
              <x-text-field v-model="fields.id" aria-label="ID" :disabled="file !== null" />
            </x-form-item>
            <x-form-item label="제목">
              <x-text-field v-model="fields.title" aria-label="제목" />
            </x-form-item>
            <x-form-item label="version">
              <x-text-field
                :model-value="fields.version"
                type="number"
                min="1"
                aria-label="version"
                @update:model-value="(value: unknown) => (fields.version = Number(value))"
              />
            </x-form-item>
            <x-form-item label="등급">
              <x-dropdown
                :items="SEVERITY_ITEMS"
                :model-value="fields.severity"
                aria-label="등급"
                @update:model-value="(value: unknown) => (fields.severity = value as RuleSeverity)"
              />
            </x-form-item>
            <x-form-item label="적용 앱">
              <x-box auto-layout="row" wrap contents-gap="small">
                <x-button
                  v-for="type in RULE_APP_TYPES"
                  :key="type"
                  :text="APP_TYPE_LABEL[type]"
                  :color="fields.appTypes.includes(type) ? 'primary' : 'neutral'"
                  :aria-pressed="fields.appTypes.includes(type)"
                  @click="toggleAppType(type)"
                />
              </x-box>
            </x-form-item>
            <x-form-item label="AI 자동 수정">
              <x-dropdown
                :items="AUTO_FIX_ITEMS"
                :model-value="fields.autoFixAllowed"
                aria-label="AI 자동 수정"
                @update:model-value="(value: unknown) => (fields.autoFixAllowed = value === true)"
              />
            </x-form-item>
            <x-form-item label="요약 (get_rules 목록에 보임)">
              <x-text-area v-model="fields.summary" :rows="2" aria-label="요약" />
            </x-form-item>
            <x-form-item v-for="name in RULE_SECTIONS" :key="name" :label="`## ${name}`">
              <x-text-area v-model="fields.sections[name]" :rows="4" :aria-label="name" />
            </x-form-item>
          </x-form>
          <p v-if="baseVersion !== null" class="x-fc--secondary">
            지금 발행된 version은 {{ baseVersion }}입니다. 내용을 바꾸면 저장할 때
            {{ baseVersion + 1 }} 이상으로 올립니다.
          </p>
        </div>
      </x-tab>

      <x-tab value="source" label="원문으로 고치기">
        <div class="rule-editor__panel">
          <x-form>
            <x-form-item label="폴더">
              <x-dropdown
                class="hp-width--u160"
                :items="FOLDER_ITEMS"
                :model-value="rawFolder"
                aria-label="원문 폴더"
                @update:model-value="(value: unknown) => (rawFolder = value as RuleFolder)"
              />
            </x-form-item>
          </x-form>
          <x-text-area v-model="raw" :rows="24" aria-label="규칙 원문" />
        </div>
      </x-tab>
    </x-tab-box>

    <p v-if="error" class="x-fc--error" role="alert">{{ error }}</p>

    <template #action>
      <x-button text="취소" @click="open = false" />
      <x-button shape="solid" color="primary" text="초안에 저장" @click="save" />
    </template>
  </x-modal>
</template>

<style scoped>
.rule-editor__panel {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  padding-top: var(--x-spacing-xs);
}
</style>
