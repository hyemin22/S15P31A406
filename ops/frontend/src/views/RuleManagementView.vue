<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, errorMessage, type ApiFieldError } from '@/api/client'
import {
  activateRuleVersion,
  deleteRuleVersion,
  getRuleBundle,
  getRuleOverview,
  previewRuleDraft,
  publishRuleDraft,
  type RuleBundle,
  type RuleDraft,
  type RuleDraftFile,
  type RuleOverview,
  type RulePreview,
  type RuleVersionItem,
} from '@/api/rule'
import { formatDate, formatHourMinute } from '@/lib/format'
import {
  parseRuleSource,
  RULE_FOLDERS,
  ruleAutoCheck,
  ruleIdOfPath,
  withAutoCheck,
  withoutAutoCheck,
  type RuleFolder,
  type RuleSeverity,
} from '@/lib/ruleSource'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import RuleEditorDialog from '@/components/rule/RuleEditorDialog.vue'
import RulePreviewDialog from '@/components/rule/RulePreviewDialog.vue'
import RuleVersionDialog from '@/components/rule/RuleVersionDialog.vue'

// 초안은 서버에 저장하지 않고 이 브라우저에만 둡니다(ADR 0025). 새로고침해도 이어서 고칠 수 있게 localStorage에 둡니다.
const DRAFT_KEY = 'gscode-ops:rule-draft'

const SEVERITY: Record<RuleSeverity, { label: string; tone: StatusTone }> = {
  BLOCK: { label: '차단', tone: 'danger' },
  WARN: { label: '경고', tone: 'warning' },
  INFO: { label: '안내', tone: 'neutral' },
}

/** AUTO_CHECK는 내용은 그대로이고 자동 검사만 바꾼 규칙입니다. */
type RowState = 'SAME' | 'ADDED' | 'MODIFIED' | 'AUTO_CHECK' | 'DELETED'
const ROW_STATE: Record<Exclude<RowState, 'SAME'>, { label: string; tone: StatusTone }> = {
  ADDED: { label: '새 규칙', tone: 'info' },
  MODIFIED: { label: '바뀜', tone: 'warning' },
  AUTO_CHECK: { label: '자동 검사 바뀜', tone: 'info' },
  DELETED: { label: '삭제 예정', tone: 'danger' },
}

/** 올린 파일을 넣을 폴더. 자동은 같은 ID 규칙의 폴더, 없으면 common입니다. */
type UploadFolder = 'auto' | RuleFolder
const UPLOAD_FOLDERS: { value: UploadFolder; label: string; hint: string }[] = [
  { value: 'auto', label: '자동', hint: '같은 ID 규칙이 있으면 그 폴더, 없으면 common' },
  { value: 'common', label: 'common', hint: '모든 앱에 적용' },
  { value: 'frontend', label: 'frontend', hint: '프론트엔드 코드에 적용' },
  { value: 'backend', label: 'backend', hint: '백엔드 코드에 적용' },
]

const UPLOAD_FOLDER_ITEMS = UPLOAD_FOLDERS.map((folder) => ({
  value: folder.value,
  text: folder.label,
}))

const VERSION_COLUMNS: XTableColumn[] = [
  { key: 'policySetVersion', label: '버전', nowrap: true },
  { key: 'checkRef', label: '검사 버전', nowrap: true },
  { key: 'autoCheckedRuleIds', label: '자동 검사' },
  { key: 'ruleCount', label: '규칙 수', align: 'right', nowrap: true },
  { key: 'basedOn', label: '바탕', nowrap: true },
  { key: 'publishedAt', label: '발행' },
  { key: 'actions', label: '작업', align: 'right', nowrap: true },
]

const DRAFT_COLUMNS: XTableColumn[] = [
  { key: 'ruleId', label: 'ID', nowrap: true },
  { key: 'title', label: '제목' },
  { key: 'severity', label: '등급', nowrap: true },
  { key: 'appTypes', label: '적용 앱' },
  { key: 'autoChecked', label: '자동 검사', nowrap: true },
  { key: 'state', label: '초안', nowrap: true },
  { key: 'actions', label: '작업', align: 'right', nowrap: true },
]

interface DraftRow {
  ruleId: string
  path: string
  /** 바탕 묶음에서 다른 폴더에 있던 규칙이면 그때의 경로 */
  movedFrom: string | null
  title: string | null
  severity: RuleSeverity | null
  appTypes: string[]
  /** Jenkins가 자동 검사할지. 검사 구현이 있고 머리말 auto_check가 true일 때만 true입니다. */
  autoChecked: boolean
  /** 마지막 검사 버전에 검사 구현이 있어 자동 검사를 켤 수 있는지 */
  checkable: boolean
  /** 머리말 auto_check가 true인지(검사 구현이 없어도) */
  requested: boolean
  state: RowState
}

const overview = ref<RuleOverview | null>(null)
const base = ref<RuleBundle | null>(null)
const draft = ref<RuleDraft | null>(null)
const loading = ref(false)
const loadError = ref<string | null>(null)
const notice = ref<string | null>(null)
const draftError = ref<string | null>(null)
const fieldErrors = ref<ApiFieldError[]>([])

const editorOpen = ref(false)
const editingPath = ref<string | null>(null)
const previewOpen = ref(false)
const preview = ref<RulePreview | null>(null)
const previewing = ref(false)
const publishConfirmOpen = ref(false)
const publishing = ref(false)
const rollbackTarget = ref<Pick<RuleVersionItem, 'policySetVersion' | 'checkRef'> | null>(null)
const rollingBack = ref(false)
const deleteTarget = ref<string | null>(null)
const deleting = ref(false)
const viewing = ref<RuleBundle | null>(null)
/** 버전 상세에서 비교할 지금 적용 중인 묶음 */
const viewingCurrent = ref<RuleBundle | null>(null)
const viewError = ref<string | null>(null)
/** 고친 초안이 있을 때 덮어쓸지 묻는, 초안으로 만들 묶음 */
const draftSource = ref<RuleBundle | null>(null)
const uploadOpen = ref(false)
const uploadFolder = ref<UploadFolder>('auto')
const fileInput = ref<HTMLInputElement | null>(null)
const folderInput = ref<HTMLInputElement | null>(null)

const baseFiles = computed(() => base.value?.rules ?? [])
const baseById = computed(() => new Map(baseFiles.value.map((rule) => [rule.ruleId, rule])))

/** 초안이 지금 적용 중인 묶음을 바탕으로 했는지. 아니면 발행할 수 없습니다(OPS-17의 409). */
const draftIsCurrent = computed(
  () => draft.value !== null && draft.value.baseVersion === overview.value?.currentVersion,
)

/** 마지막 검사 버전에 검사 구현이 있어 자동 검사를 켤 수 있는 규칙 */
const checkable = computed(() => new Set(overview.value?.checkableRuleIds ?? []))

const rows = computed<DraftRow[]>(() => {
  const files = draft.value?.files ?? []
  const draftIds = new Set(files.map((file) => ruleIdOfPath(file.path)))
  const current = files.map((file): DraftRow => {
    const ruleId = ruleIdOfPath(file.path)
    const parsed = parseRuleSource(file.path, file.source)
    const before = baseById.value.get(ruleId)
    const requested = ruleAutoCheck(file.source)
    const autoChecked = requested && checkable.value.has(ruleId)
    // 자동 검사 줄은 내용 변경으로 보지 않습니다(서버도 같은 기준으로 version을 올리라고 하지 않습니다).
    const state: RowState = !before
      ? 'ADDED'
      : withoutAutoCheck(before.source) !== withoutAutoCheck(file.source) ||
          before.path !== file.path
        ? 'MODIFIED'
        : before.autoChecked !== autoChecked
          ? 'AUTO_CHECK'
          : 'SAME'
    return {
      ruleId,
      path: file.path,
      movedFrom: before && before.path !== file.path ? before.path : null,
      title: parsed?.title ?? null,
      severity: parsed?.severity ?? null,
      appTypes: parsed?.appTypes ?? [],
      autoChecked,
      checkable: checkable.value.has(ruleId),
      requested,
      state,
    }
  })
  const deleted = baseFiles.value
    .filter((rule) => !draftIds.has(rule.ruleId))
    .map((rule): DraftRow => ({
      ruleId: rule.ruleId,
      path: rule.path,
      movedFrom: null,
      title: rule.title,
      severity: rule.severity,
      appTypes: rule.appTypes,
      autoChecked: rule.autoChecked,
      checkable: checkable.value.has(rule.ruleId),
      requested: rule.autoChecked,
      state: 'DELETED',
    }))
  return [...current, ...deleted].sort((a, b) => a.ruleId.localeCompare(b.ruleId))
})

/** 표 칸에서 쓰는 등급·초안 상태 배지(행에 등급이 있고 SAME이 아닐 때만 부릅니다) */
function severityOf(row: DraftRow) {
  return SEVERITY[row.severity ?? 'INFO']
}
function stateOf(row: DraftRow) {
  return ROW_STATE[row.state === 'SAME' ? 'MODIFIED' : row.state]
}

const changed = computed(() => rows.value.some((row) => row.state !== 'SAME'))
/** 바탕 묶음의 검사 버전이 마지막 검사 버전이 아니면 바뀐 규칙이 없어도 발행해 검사 버전을 올릴 수 있습니다. */
const checkRefOutdated = computed(
  () => !!base.value && !!overview.value && base.value.checkRef !== overview.value.latestCheckRef,
)
/** 머리말은 auto_check: true인데 검사 구현이 없어 AI 안내만 하는 규칙 */
const unsupportedAutoChecks = computed(() =>
  rows.value.filter((row) => row.state !== 'DELETED' && row.requested && !row.checkable),
)
/** 미리보기의 바뀐 점에는 폴더 이동이 없어서 따로 보여 줍니다. */
const moves = computed(() =>
  rows.value.flatMap((row) => (row.movedFrom ? [{ from: row.movedFrom, to: row.path }] : [])),
)
const editingFile = computed(
  () => draft.value?.files.find((file) => file.path === editingPath.value) ?? null,
)
const editingBaseVersion = computed(() => {
  const file = editingFile.value
  return file ? (baseById.value.get(ruleIdOfPath(file.path))?.ruleVersion ?? null) : null
})
const otherIds = computed(() =>
  (draft.value?.files ?? [])
    .filter((file) => file.path !== editingPath.value)
    .map((file) => ruleIdOfPath(file.path)),
)

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

function isDraftFile(value: unknown): value is RuleDraftFile {
  return isRecord(value) && typeof value.path === 'string' && typeof value.source === 'string'
}

/** 이 브라우저에 남겨 둔 초안. 형식이 다르면(다른 버전의 화면이 남긴 값) 없는 것으로 봅니다. */
function storedDraft(): RuleDraft | null {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(DRAFT_KEY) ?? 'null')
    if (!isRecord(value)) return null
    const baseVersion = value.baseVersion
    if (typeof baseVersion !== 'string' && baseVersion !== null) return null
    const files = value.files
    if (!Array.isArray(files) || !files.every(isDraftFile)) return null
    return { baseVersion, files }
  } catch {
    return null
  }
}

/**
 * 묶음의 규칙을 초안 파일로 만듭니다. 운영 관리 이전 묶음의 파일에는 auto_check가 없어서,
 * 묶음의 자동 검사 여부를 머리말에 적어 둡니다. 머리말이 초안의 자동 검사 선택입니다.
 */
function draftFile(rule: RuleBundle['rules'][number]): RuleDraftFile {
  return { path: rule.path, source: withAutoCheck(rule.source, rule.autoChecked) }
}

/** 바탕 묶음이 없으면(첫 묶음 발행 전) 빈 초안입니다. */
function freshDraft(bundle: RuleBundle | null): RuleDraft {
  return {
    baseVersion: bundle?.policySetVersion ?? null,
    files: bundle?.rules.map(draftFile) ?? [],
  }
}

function bundleOrNull(version: string | null): Promise<RuleBundle | null> {
  return version ? getRuleBundle(version) : Promise.resolve(null)
}

watch(
  draft,
  (value) => {
    if (!value) return
    // 바뀐 것이 없으면 저장해 둘 초안도 없습니다.
    if (changed.value) localStorage.setItem(DRAFT_KEY, JSON.stringify(value))
    else localStorage.removeItem(DRAFT_KEY)
  },
  { deep: true },
)

async function load() {
  loading.value = true
  loadError.value = null
  try {
    const result = await getRuleOverview()
    overview.value = result
    const stored = storedDraft()
    // 남겨 둔 초안이 있으면 그 바탕 묶음과 비교해야 바뀐 점을 바르게 보여 줄 수 있습니다.
    const baseVersion = stored ? stored.baseVersion : result.currentVersion
    try {
      base.value = await bundleOrNull(baseVersion)
      draft.value = stored ?? freshDraft(base.value)
    } catch (error) {
      if (!stored || !(error instanceof ApiError) || error.status !== 404) throw error
      localStorage.removeItem(DRAFT_KEY)
      base.value = await bundleOrNull(result.currentVersion)
      draft.value = freshDraft(base.value)
    }
  } catch (error) {
    loadError.value = errorMessage(error, '규칙 묶음을 찾을 수 없습니다.')
  } finally {
    loading.value = false
  }
}

onMounted(load)

function clearMessages() {
  notice.value = null
  draftError.value = null
  fieldErrors.value = []
}

function openEditor(path: string | null) {
  clearMessages()
  editingPath.value = path
  editorOpen.value = true
}

function saveFile(file: RuleDraftFile) {
  if (!draft.value) return
  const files = draft.value.files.filter(
    (item) => item.path !== editingPath.value && item.path !== file.path,
  )
  draft.value.files = [...files, file].sort((a, b) => a.path.localeCompare(b.path))
}

/** 자동 검사를 켜고 끕니다. 규칙 파일 머리말의 auto_check를 바꾸므로 발행되는 파일에도 남습니다. */
function setAutoCheck(path: string, enabled: boolean) {
  clearMessages()
  if (!draft.value) return
  draft.value.files = draft.value.files.map((file) =>
    file.path === path ? { ...file, source: withAutoCheck(file.source, enabled) } : file,
  )
}

function removeFile(path: string) {
  clearMessages()
  if (draft.value) draft.value.files = draft.value.files.filter((file) => file.path !== path)
}

function restoreFile(ruleId: string) {
  clearMessages()
  const rule = baseById.value.get(ruleId)
  if (!draft.value || !rule) return
  draft.value.files = [...draft.value.files, draftFile(rule)].sort((a, b) =>
    a.path.localeCompare(b.path),
  )
}

function discardDraft() {
  clearMessages()
  localStorage.removeItem(DRAFT_KEY)
  void load()
}

function folderOf(path: string): string {
  return path.split('/')[0] ?? ''
}

/** 초안에 규칙 파일 하나를 넣습니다. 같은 ID가 있으면 바꾸고, 다른 폴더에 있었으면 옮긴 경로를 돌려줍니다. */
function putFile(path: string, source: string): string | null {
  if (!draft.value) return null
  const id = ruleIdOfPath(path)
  const before = draft.value.files.find((item) => ruleIdOfPath(item.path) === id)
  draft.value.files = [
    ...draft.value.files.filter((item) => ruleIdOfPath(item.path) !== id),
    { path, source },
  ].sort((a, b) => a.path.localeCompare(b.path))
  return before && before.path !== path ? before.path : null
}

/** 올린 결과를 알립니다. 넣지 않은 파일은 이유와 함께, 폴더를 옮긴 규칙은 어디서 어디로인지 보여 줍니다. */
function reportUpload(added: number, moved: string[], skipped: ApiFieldError[]) {
  uploadOpen.value = false
  const movedText = moved.length ? ` 폴더를 옮긴 규칙: ${moved.join(', ')}` : ''
  if (added) notice.value = `규칙 파일 ${added}개를 초안에 넣었습니다.${movedText}`
  if (skipped.length) {
    draftError.value = `넣지 않은 파일 ${skipped.length}개가 있습니다.`
    fieldErrors.value = skipped
  }
}

/**
 * 고른 .md 파일을 초안에 넣습니다. 규칙 ID는 머리말 id나 파일 이름(G-xx.md)에서 찾습니다.
 * 폴더를 고르지 않았으면(자동) 같은 ID 규칙의 폴더나 common에, 골랐으면 모두 그 폴더에 넣습니다.
 */
async function uploadFiles(event: Event) {
  clearMessages()
  const input = event.target
  if (!(input instanceof HTMLInputElement) || !input.files || !draft.value) return
  const moved: string[] = []
  const skipped: ApiFieldError[] = []
  let added = 0
  for (const file of Array.from(input.files)) {
    const source = await file.text()
    const id = source.match(/^id:\s*(G-\d{2})\s*$/m)?.[1] ?? file.name.match(/^(G-\d{2})\.md$/)?.[1]
    if (!id) {
      skipped.push({ field: file.name, reason: '규칙 ID(G-xx)를 찾을 수 없습니다.' })
      continue
    }
    const existing = draft.value.files.find((item) => ruleIdOfPath(item.path) === id)
    const folder =
      uploadFolder.value === 'auto'
        ? folderOf(existing?.path ?? baseById.value.get(id)?.path ?? 'common/')
        : uploadFolder.value
    const path = `${folder}/${id}.md`
    const from = putFile(path, source)
    if (from) moved.push(`${from} → ${path}`)
    added += 1
  }
  input.value = ''
  reportUpload(added, moved, skipped)
}

/**
 * 고른 폴더(예: development-guardrail/policies) 안의 common·frontend·backend 아래 G-xx.md를 각 폴더로 넣습니다.
 * 세 폴더 밖의 파일, 규칙 형식이 아니거나 id가 파일 이름과 다른 파일, 같은 ID가 두 번 나온 파일은 넣지 않습니다.
 */
async function uploadFolderTree(event: Event) {
  clearMessages()
  const input = event.target
  if (!(input instanceof HTMLInputElement) || !input.files || !draft.value) return
  const moved: string[] = []
  const skipped: ApiFieldError[] = []
  const seen = new Set<string>()
  let added = 0
  for (const file of Array.from(input.files)) {
    const relative = file.webkitRelativePath || file.name
    const parts = relative.split('/')
    const folder = RULE_FOLDERS.find((name) => name === parts[parts.length - 2])
    const name = parts[parts.length - 1] ?? ''
    if (!folder || !/^G-\d{2}\.md$/.test(name)) {
      skipped.push({
        field: relative,
        reason: 'common·frontend·backend 폴더 아래 G-xx.md가 아닙니다.',
      })
      continue
    }
    const path = `${folder}/${name}`
    const source = await file.text()
    const id = ruleIdOfPath(path)
    if (parseRuleSource(path, source)?.id !== id) {
      skipped.push({ field: relative, reason: '규칙 형식이 아니거나 id가 파일 이름과 다릅니다.' })
      continue
    }
    if (seen.has(id)) {
      skipped.push({ field: relative, reason: `${id}가 다른 폴더에도 있습니다.` })
      continue
    }
    seen.add(id)
    const from = putFile(path, source)
    if (from) moved.push(`${from} → ${path}`)
    added += 1
  }
  input.value = ''
  reportUpload(added, moved, skipped)
}

function showDraftError(error: unknown) {
  if (error instanceof ApiError && error.status === 400 && error.fields.length) {
    fieldErrors.value = error.fields
    draftError.value = '고칠 곳이 있습니다. 아래 파일을 고친 뒤 다시 미리보기하세요.'
  } else if (error instanceof ApiError && error.status === 409) {
    draftError.value =
      '그사이 다른 관리자가 규칙을 발행하거나 현재 버전을 바꿨습니다. 초안을 버리고 다시 시작하세요.'
  } else {
    draftError.value = errorMessage(error, '바탕 규칙 묶음을 찾을 수 없습니다.')
  }
}

async function openPreview() {
  if (!draft.value) return
  clearMessages()
  previewing.value = true
  try {
    preview.value = await previewRuleDraft(draft.value)
    previewOpen.value = true
  } catch (error) {
    showDraftError(error)
  } finally {
    previewing.value = false
  }
}

async function publish() {
  if (!draft.value) return
  publishing.value = true
  try {
    const result = await publishRuleDraft(draft.value)
    publishConfirmOpen.value = false
    previewOpen.value = false
    localStorage.removeItem(DRAFT_KEY)
    await load()
    notice.value = `${result.policySetVersion}을 발행했습니다. 다음 배포 요청부터 적용됩니다.`
  } catch (error) {
    publishConfirmOpen.value = false
    previewOpen.value = false
    showDraftError(error)
  } finally {
    publishing.value = false
  }
}

async function rollback() {
  const target = rollbackTarget.value
  if (!target) return
  rollingBack.value = true
  clearMessages()
  try {
    await activateRuleVersion(target.policySetVersion)
    rollbackTarget.value = null
    viewing.value = null
    await load()
    notice.value = `현재 버전을 ${target.policySetVersion}으로 바꿨습니다. 다음 배포 요청부터 적용됩니다.`
  } catch (error) {
    rollbackTarget.value = null
    draftError.value = errorMessage(error, '규칙 묶음을 찾을 수 없습니다.')
  } finally {
    rollingBack.value = false
  }
}

/** 지금 적용 중인 묶음. 초안의 바탕이 현재 버전이면 이미 읽은 것을 씁니다. */
async function currentBundle(): Promise<RuleBundle | null> {
  const version = overview.value?.currentVersion
  if (!version) return null
  return base.value?.policySetVersion === version ? base.value : getRuleBundle(version)
}

async function viewVersion(version: string) {
  viewError.value = null
  try {
    const bundle = await getRuleBundle(version)
    viewingCurrent.value = bundle.current ? bundle : await currentBundle()
    viewing.value = bundle
  } catch (error) {
    viewError.value = errorMessage(error, '규칙 묶음을 찾을 수 없습니다.')
  }
}

async function deleteVersion() {
  const version = deleteTarget.value
  if (!version) return
  deleting.value = true
  clearMessages()
  try {
    await deleteRuleVersion(version)
    deleteTarget.value = null
    viewing.value = null
    overview.value = await getRuleOverview()
    notice.value = `${version}을 지웠습니다.`
  } catch (error) {
    deleteTarget.value = null
    viewError.value = errorMessage(error, '규칙 묶음을 찾을 수 없습니다.')
  } finally {
    deleting.value = false
  }
}

/** 고친 초안이 있으면 덮어쓸지 먼저 묻습니다. */
function requestVersionDraft() {
  if (!viewing.value) return
  if (changed.value) draftSource.value = viewing.value
  else void draftFromVersion(viewing.value)
}

/**
 * 고른 묶음의 규칙으로 초안을 새로 만듭니다. 바탕은 지금 적용 중인 묶음이라 고친 뒤 그대로 발행할 수 있습니다.
 * 현재 버전과 내용이 다른데 version이 같거나 낮은 규칙은 발행 검증(version을 올려야 함)을 통과하도록 현재 version + 1로 올립니다.
 */
async function draftFromVersion(bundle: RuleBundle) {
  clearMessages()
  try {
    const current = await currentBundle()
    if (!current) return
    const now = new Map(current.rules.map((rule) => [rule.ruleId, rule]))
    const bumped: string[] = []
    const files = bundle.rules.map((rule): RuleDraftFile => {
      const other = now.get(rule.ruleId)
      const file = draftFile(rule)
      if (
        !other ||
        withoutAutoCheck(other.source) === withoutAutoCheck(rule.source) ||
        rule.ruleVersion > other.ruleVersion
      ) {
        return file
      }
      const version = other.ruleVersion + 1
      bumped.push(`${rule.ruleId} → version ${version}`)
      return {
        path: rule.path,
        source: file.source.replace(/^version:[ \t]*\d+/m, `version: ${version}`),
      }
    })
    base.value = current
    draft.value = { baseVersion: current.policySetVersion, files }
    draftSource.value = null
    viewing.value = null
    const bumpedText = bumped.length
      ? ` 현재 버전과 내용이 달라 version을 올린 규칙: ${bumped.join(', ')}`
      : ''
    notice.value = `${bundle.policySetVersion}의 규칙으로 초안을 만들었습니다. 바탕은 지금 버전 ${current.policySetVersion}입니다.${bumpedText}`
  } catch (error) {
    draftSource.value = null
    viewError.value = errorMessage(error, '규칙 묶음을 찾을 수 없습니다.')
  }
}
</script>

<template>
  <PageHeader title="개발 규칙" />

  <p v-if="loadError" class="x-fc--error" role="alert">{{ loadError }}</p>
  <p v-if="notice" class="x-fc--success" role="status">{{ notice }}</p>

  <SectionCard v-if="overview" title="규칙 묶음 버전">
    <template #actions>
      <span class="x-fc--secondary">
        지금 적용 중:
        <strong class="x-fc--base">{{ overview.currentVersion ?? '없음' }}</strong>
      </span>
    </template>
    <x-table
      :columns="VERSION_COLUMNS"
      :rows="overview.versions"
      row-key="policySetVersion"
      caption="규칙 묶음 버전"
      empty-text="아직 발행된 규칙 묶음이 없습니다."
    >
      <template #cell-policySetVersion="{ row }">
        <span class="rule-table__version">
          <b>{{ row.policySetVersion }}</b>
          <StatusBadge v-if="row.current" tone="success">적용 중</StatusBadge>
        </span>
      </template>
      <template #cell-autoCheckedRuleIds="{ row }">
        {{ row.autoCheckedRuleIds.join(', ') || '없음' }}
      </template>
      <template #cell-basedOn="{ row }">{{ row.basedOn ?? 'Git 원본' }}</template>
      <template #cell-publishedAt="{ row }">
        <template v-if="row.publishedAt">
          {{ formatDate(row.publishedAt) }} {{ formatHourMinute(row.publishedAt) }}
        </template>
        <template v-if="row.publishedBy">
          · {{ row.publishedBy.name ?? `회원 ${row.publishedBy.memberId}` }}
        </template>
      </template>
      <template #cell-actions="{ row }">
        <x-box auto-layout="row" justify="end" contents-gap="small">
          <x-button
            size="small"
            shape="borderless"
            text="상세"
            @click="viewVersion(row.policySetVersion)"
          />
          <x-button
            v-if="!row.current"
            size="small"
            icon="reverse-left"
            text="이 버전으로 롤백"
            @click="rollbackTarget = row"
          />
        </x-box>
      </template>
    </x-table>
    <div v-if="!overview.currentVersion" class="rule-page__stack" role="status">
      <p>
        아직 발행된 규칙 묶음이 없습니다. 그동안 AI는 get_rules로 규칙을 받지 못하고, 개발 배포
        요청도 받지 않습니다.
      </p>
      <p class="x-fc--secondary">
        아래 초안에서 새 규칙을 만들거나 「규칙 파일 올리기」로 development-guardrail/policies
        폴더를 올린 뒤 미리보기 후 발행하면 첫 묶음이 됩니다. 새 환경을 준비할 때 Git 원본을 그대로
        올리는 방법은 docs/wiki/03-conventions/aws-infra-setup.md의 「첫 규칙 묶음 발행」에
        있습니다.
      </p>
    </div>
    <p v-if="viewError" class="x-fc--error" role="alert">{{ viewError }}</p>
  </SectionCard>

  <SectionCard v-if="draft" title="초안">
    <template #actions>
      <x-button icon="plus" text="새 규칙" @click="openEditor(null)" />
      <x-button icon="upload-01" text="규칙 파일 올리기" @click="uploadOpen = true" />
      <x-button text="초안 버리기" :disabled="!changed" @click="discardDraft" />
      <x-button
        shape="solid"
        color="primary"
        :text="previewing ? '확인 중…' : '미리보기 후 발행'"
        :disabled="(!changed && !checkRefOutdated) || !draftIsCurrent || previewing"
        @click="openPreview"
      />
    </template>

    <p v-if="overview" class="x-fc--secondary">
      발행하면 Jenkins 검사 버전 {{ overview.latestCheckRef }}이 붙습니다. 자동 검사는 이 검사
      버전에 검사 구현이 있는 규칙({{ overview.checkableRuleIds.join(', ') || '없음' }})만 켤 수
      있고, 나머지 규칙은 AI 안내만 합니다.
      <template v-if="checkRefOutdated">
        지금 바탕({{ base?.policySetVersion }})의 검사 버전은 {{ base?.checkRef }}입니다.
      </template>
    </p>
    <ul v-if="unsupportedAutoChecks.length" class="rule-page__bullets x-fc--warning" role="status">
      <li v-for="row in unsupportedAutoChecks" :key="row.ruleId">
        {{ row.ruleId }}는 머리말이 auto_check: true지만 검사 버전 {{ overview?.latestCheckRef }}에
        검사 구현이 없어 AI 안내만 합니다.
      </li>
    </ul>

    <p v-if="!draftIsCurrent" class="x-fc--error" role="alert">
      이 초안의 바탕({{ draft.baseVersion ?? '없음' }})이 지금 적용 중인 버전({{
        overview?.currentVersion ?? '없음'
      }})이 아니라 발행할 수 없습니다. 초안을 버리고 다시 시작하세요.
    </p>
    <div v-if="draftError" class="rule-page__stack x-fc--error" role="alert">
      <p>{{ draftError }}</p>
      <ul v-if="fieldErrors.length" class="rule-page__bullets">
        <li v-for="field in fieldErrors" :key="field.field + field.reason">
          {{ field.field }}: {{ field.reason }}
        </li>
      </ul>
    </div>

    <x-table
      :columns="DRAFT_COLUMNS"
      :rows="rows"
      row-key="ruleId"
      caption="초안 규칙"
      empty-text="규칙이 없습니다."
    >
      <template #cell-ruleId="{ row }">
        <b>{{ row.ruleId }}</b>
      </template>
      <template #cell-title="{ row }">
        <span v-if="row.title">{{ row.title }}</span>
        <span v-else class="x-fc--error">형식 확인 필요</span>
        <span class="rule-table__sub x-fc--secondary">{{ row.path }}</span>
        <span v-if="row.movedFrom" class="rule-table__sub x-fc--warning">
          {{ row.movedFrom }}에서 폴더 옮김
        </span>
      </template>
      <template #cell-severity="{ row }">
        <StatusBadge v-if="row.severity" :tone="severityOf(row).tone">
          {{ severityOf(row).label }}
        </StatusBadge>
      </template>
      <template #cell-appTypes="{ row }">{{ row.appTypes.join(', ') }}</template>
      <template #cell-autoChecked="{ row }">
        <x-switch
          v-if="row.checkable && row.state !== 'DELETED'"
          :model-value="row.autoChecked"
          :text="row.autoChecked ? '자동 검사' : 'AI 안내만'"
          :aria-label="`${row.ruleId} 자동 검사`"
          @update:model-value="setAutoCheck(row.path, $event)"
        />
        <x-switch
          v-else
          :model-value="row.autoChecked"
          disabled
          :text="
            row.checkable
              ? row.autoChecked
                ? '자동 검사'
                : 'AI 안내만'
              : '검사 구현 없음, AI 안내만'
          "
          :aria-label="`${row.ruleId} 자동 검사`"
        />
      </template>
      <template #cell-state="{ row }">
        <StatusBadge v-if="row.state !== 'SAME'" :tone="stateOf(row).tone">
          {{ stateOf(row).label }}
        </StatusBadge>
      </template>
      <template #cell-actions="{ row }">
        <x-box v-if="row.state === 'DELETED'" auto-layout="row" justify="end">
          <x-button
            size="small"
            shape="borderless"
            text="되살리기"
            @click="restoreFile(row.ruleId)"
          />
        </x-box>
        <x-box v-else auto-layout="row" justify="end" contents-gap="xsmall">
          <x-icon-button
            icon="edit-01"
            shape="borderless"
            size="small"
            :label="`${row.ruleId} 고치기`"
            @click="openEditor(row.path)"
          />
          <x-icon-button
            icon="trash-01"
            shape="borderless"
            size="small"
            :label="`${row.ruleId} 삭제`"
            @click="removeFile(row.path)"
          />
        </x-box>
      </template>
    </x-table>
  </SectionCard>

  <LoadingRegion v-if="loading && !overview" label="규칙 묶음을 불러오는 중">
    <SkeletonCard :lines="4" />
    <SkeletonCard :lines="5" />
  </LoadingRegion>

  <RuleEditorDialog
    v-model:open="editorOpen"
    :file="editingFile"
    :base-version="editingBaseVersion"
    :other-ids="otherIds"
    @save="saveFile"
  />

  <x-modal v-model:open="uploadOpen" title="규칙 파일 올리기">
    <p class="x-fc--secondary">
      올린 파일은 초안에만 들어갑니다. 같은 ID 규칙이 있으면 그 규칙을 바꿉니다.
    </p>

    <section class="rule-page__stack" aria-label=".md 파일 올리기">
      <x-header size="h5" as="h4">.md 파일 고르기</x-header>
      <x-box auto-layout="row" align="center" wrap contents-gap="small">
        <x-dropdown
          class="hp-width--u160"
          :items="UPLOAD_FOLDER_ITEMS"
          :model-value="uploadFolder"
          aria-label="넣을 폴더"
          @update:model-value="(value: unknown) => (uploadFolder = value as UploadFolder)"
        />
        <x-button icon="file-04" text=".md 파일 고르기" @click="fileInput?.click()" />
        <input
          ref="fileInput"
          type="file"
          accept=".md,text/markdown"
          multiple
          hidden
          aria-label="규칙 파일 올리기"
          @change="uploadFiles"
        />
      </x-box>
      <ul class="x-fc--secondary">
        <li v-for="folder in UPLOAD_FOLDERS" :key="folder.value">
          <strong class="x-fc--base">{{ folder.label }}</strong
          >: {{ folder.hint }}
        </li>
      </ul>
      <p class="x-fc--secondary">
        폴더를 고르면 올린 파일을 모두 그 폴더에 넣고, 같은 ID 규칙이 다른 폴더에 있으면 그 폴더로
        옮깁니다.
      </p>
    </section>

    <section class="rule-page__stack" aria-label="폴더째 올리기">
      <x-header size="h5" as="h4">폴더째 올리기</x-header>
      <p class="x-fc--secondary">
        development-guardrail/policies처럼 common·frontend·backend 폴더를 담은 폴더를 고르면 각
        폴더의 G-xx.md를 그 폴더로 넣습니다. 그 밖의 파일과 형식이 틀린 파일은 건너뛰고 알려
        드립니다.
      </p>
      <x-button class="hp-fit" icon="folder" text="폴더 고르기" @click="folderInput?.click()" />
      <input
        ref="folderInput"
        type="file"
        webkitdirectory
        multiple
        hidden
        aria-label="규칙 폴더 올리기"
        @change="uploadFolderTree"
      />
    </section>
  </x-modal>

  <RulePreviewDialog
    v-model:open="previewOpen"
    :preview="preview"
    :publishing="publishing"
    :can-publish="draftIsCurrent"
    :moves="moves"
    @publish="publishConfirmOpen = true"
  />

  <x-modal v-model:open="publishConfirmOpen" alert title="규칙 묶음 발행">
    <p>
      {{ preview?.policySetVersion }}으로 발행하고 현재 버전으로 바꿉니다. AI는 바로 새 규칙을 받고,
      다음 배포 요청부터 Jenkins가 검사 버전 {{ preview?.checkRef }}로 판정합니다. 발행한 버전은
      고치거나 지울 수 없고, 필요하면 이전 버전으로 되돌립니다.
    </p>
    <template #action>
      <x-button text="취소" :disabled="publishing" @click="publishConfirmOpen = false" />
      <x-button
        shape="solid"
        color="primary"
        :text="publishing ? '발행 중…' : '발행'"
        :disabled="publishing"
        @click="publish"
      />
    </template>
  </x-modal>

  <x-modal
    :open="rollbackTarget !== null"
    alert
    title="이 버전으로 롤백"
    @update:open="(open: boolean) => !open && (rollbackTarget = null)"
  >
    <p>
      현재 버전을 {{ rollbackTarget?.policySetVersion }}(검사 버전
      {{ rollbackTarget?.checkRef }})으로 바꿉니다. AI는 다음 get_rules·get_rule 조회부터 이 버전의
      규칙을 받고, 다음 배포 요청부터 Jenkins는 검사 버전 {{ rollbackTarget?.checkRef }}로
      판정합니다. 새 버전을 만들지 않고, 지금 버전 {{ overview?.currentVersion }}도 지우지 않습니다.
      작성 중인 초안은 바탕이 달라져 발행할 수 없게 됩니다.
    </p>
    <template #action>
      <x-button text="취소" :disabled="rollingBack" @click="rollbackTarget = null" />
      <x-button
        shape="solid"
        color="error"
        :text="rollingBack ? '바꾸는 중…' : '롤백'"
        :disabled="rollingBack"
        @click="rollback"
      />
    </template>
  </x-modal>

  <RuleVersionDialog
    :open="viewing !== null"
    :bundle="viewing"
    :current="viewingCurrent"
    @update:open="(open: boolean) => !open && (viewing = null)"
    @rollback="viewing && (rollbackTarget = viewing)"
    @delete="viewing && (deleteTarget = viewing.policySetVersion)"
    @draft="requestVersionDraft"
  />

  <x-modal
    :open="deleteTarget !== null"
    alert
    title="규칙 묶음 버전 삭제"
    @update:open="(open: boolean) => !open && (deleteTarget = null)"
  >
    <p>
      {{ deleteTarget }}의 규칙 파일을 지웁니다. 버전 목록과 롤백에서 사라지고, 지난 배포 결과에
      남은 이 버전이나 AI가 이 버전을 지정해 get_rule을 부르면 찾을 수 없습니다. 지운 버전 이름은
      다시 쓰지 않습니다. 현재 적용 중인 버전은 지울 수 없습니다.
    </p>
    <template #action>
      <x-button text="취소" :disabled="deleting" @click="deleteTarget = null" />
      <x-button
        shape="solid"
        color="error"
        :text="deleting ? '지우는 중…' : '삭제'"
        :disabled="deleting"
        @click="deleteVersion"
      />
    </template>
  </x-modal>

  <x-modal
    :open="draftSource !== null"
    alert
    title="이 버전으로 초안 만들기"
    @update:open="(open: boolean) => !open && (draftSource = null)"
  >
    <p>
      지금 초안에 고친 내용이 있습니다. {{ draftSource?.policySetVersion }}의 규칙으로 초안을
      덮어쓰면 고친 내용은 사라집니다.
    </p>
    <template #action>
      <x-button text="취소" @click="draftSource = null" />
      <x-button
        shape="solid"
        color="error"
        text="덮어쓰기"
        @click="draftSource && draftFromVersion(draftSource)"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.rule-page__stack {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.rule-page__bullets {
  padding-left: var(--x-spacing-lg-xl);
  list-style: disc;
}
.rule-table__version {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.rule-table__sub {
  display: block;
  font-size: 12px;
  line-height: 18px;
}
</style>
