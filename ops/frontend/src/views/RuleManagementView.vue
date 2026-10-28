<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  FileTextIcon,
  FolderOpenIcon,
  PencilIcon,
  PlusIcon,
  Trash2Icon,
  Undo2Icon,
  UploadIcon,
} from '@lucide/vue'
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
  ruleIdOfPath,
  type RuleFolder,
  type RuleSeverity,
} from '@/lib/ruleSource'
import { Button } from '@/components/ui/button'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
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

type RowState = 'SAME' | 'ADDED' | 'MODIFIED' | 'DELETED'
const ROW_STATE: Record<Exclude<RowState, 'SAME'>, { label: string; tone: StatusTone }> = {
  ADDED: { label: '새 규칙', tone: 'info' },
  MODIFIED: { label: '바뀜', tone: 'warning' },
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

interface DraftRow {
  ruleId: string
  path: string
  /** 바탕 묶음에서 다른 폴더에 있던 규칙이면 그때의 경로 */
  movedFrom: string | null
  title: string | null
  severity: RuleSeverity | null
  appTypes: string[]
  autoChecked: boolean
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

const rows = computed<DraftRow[]>(() => {
  const files = draft.value?.files ?? []
  const draftIds = new Set(files.map((file) => ruleIdOfPath(file.path)))
  const current = files.map((file): DraftRow => {
    const ruleId = ruleIdOfPath(file.path)
    const parsed = parseRuleSource(file.path, file.source)
    const before = baseById.value.get(ruleId)
    const state: RowState = !before
      ? 'ADDED'
      : before.source !== file.source || before.path !== file.path
        ? 'MODIFIED'
        : 'SAME'
    return {
      ruleId,
      path: file.path,
      movedFrom: before && before.path !== file.path ? before.path : null,
      title: parsed?.title ?? null,
      severity: parsed?.severity ?? null,
      appTypes: parsed?.appTypes ?? [],
      autoChecked: before?.autoChecked ?? false,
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
      state: 'DELETED',
    }))
  return [...current, ...deleted].sort((a, b) => a.ruleId.localeCompare(b.ruleId))
})

const changed = computed(() => rows.value.some((row) => row.state !== 'SAME'))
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

/** 바탕 묶음이 없으면(첫 묶음 발행 전) 빈 초안입니다. */
function freshDraft(bundle: RuleBundle | null): RuleDraft {
  return {
    baseVersion: bundle?.policySetVersion ?? null,
    files: bundle?.rules.map((rule) => ({ path: rule.path, source: rule.source })) ?? [],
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

function removeFile(path: string) {
  clearMessages()
  if (draft.value) draft.value.files = draft.value.files.filter((file) => file.path !== path)
}

function restoreFile(ruleId: string) {
  clearMessages()
  const rule = baseById.value.get(ruleId)
  if (!draft.value || !rule) return
  draft.value.files = [...draft.value.files, { path: rule.path, source: rule.source }].sort(
    (a, b) => a.path.localeCompare(b.path),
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
      if (!other || other.source === rule.source || rule.ruleVersion > other.ruleVersion) {
        return { path: rule.path, source: rule.source }
      }
      const version = other.ruleVersion + 1
      bumped.push(`${rule.ruleId} → version ${version}`)
      return {
        path: rule.path,
        source: rule.source.replace(/^version:[ \t]*\d+/m, `version: ${version}`),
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
  <PageHeader title="개발 규칙">
    <template #description>
      <p class="text-muted-foreground">
        AI가 GSCode MCP의 get_rules·get_rule로 받는 규칙 묶음입니다. 발행하면 새 버전이 되고 다음
        배포 요청부터 적용됩니다.
      </p>
    </template>
  </PageHeader>

  <p v-if="loadError" class="text-danger" role="alert">{{ loadError }}</p>
  <p v-if="notice" class="text-success" role="status">{{ notice }}</p>

  <SectionCard v-if="overview" title="규칙 묶음 버전">
    <template #actions>
      <span class="text-caption text-muted-foreground">
        지금 적용 중:
        <strong class="text-foreground">{{ overview.currentVersion ?? '없음' }}</strong>
      </span>
    </template>
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>버전</TableHead>
          <TableHead>검사 버전</TableHead>
          <TableHead class="text-right">규칙 수</TableHead>
          <TableHead>바탕</TableHead>
          <TableHead>발행</TableHead>
          <TableHead class="text-right">작업</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableEmpty v-if="!overview.versions.length" :colspan="6">
          아직 발행된 규칙 묶음이 없습니다.
        </TableEmpty>
        <TableRow v-for="version in overview.versions" :key="version.policySetVersion">
          <TableCell class="font-bold">
            {{ version.policySetVersion }}
            <StatusBadge v-if="version.current" tone="success" class="ml-2">적용 중</StatusBadge>
          </TableCell>
          <TableCell>{{ version.checkRef }}</TableCell>
          <TableCell class="text-right">{{ version.ruleCount }}</TableCell>
          <TableCell>{{ version.basedOn ?? 'Git 원본' }}</TableCell>
          <TableCell>
            <template v-if="version.publishedAt">
              {{ formatDate(version.publishedAt) }} {{ formatHourMinute(version.publishedAt) }}
            </template>
            <template v-if="version.publishedBy">
              · {{ version.publishedBy.name ?? `회원 ${version.publishedBy.memberId}` }}
            </template>
          </TableCell>
          <TableCell class="text-right">
            <div class="flex justify-end gap-2">
              <Button variant="ghost" size="sm" @click="viewVersion(version.policySetVersion)">
                상세
              </Button>
              <Button
                v-if="!version.current"
                variant="outline"
                size="sm"
                @click="rollbackTarget = version"
              >
                <Undo2Icon aria-hidden="true" />
                이 버전으로 롤백
              </Button>
            </div>
          </TableCell>
        </TableRow>
      </TableBody>
    </Table>
    <div v-if="!overview.currentVersion" class="flex flex-col gap-1" role="status">
      <p>
        아직 발행된 규칙 묶음이 없습니다. 그동안 AI는 get_rules로 규칙을 받지 못하고, 개발 배포
        요청도 받지 않습니다.
      </p>
      <p class="text-caption text-muted-foreground">
        아래 초안에서 새 규칙을 만들거나 「규칙 파일 올리기」로 development-guardrail/policies
        폴더를 올린 뒤 미리보기 후 발행하면 첫 묶음이 됩니다. 새 환경을 준비할 때 Git 원본을 그대로
        올리는 방법은 docs/wiki/03-conventions/aws-infra-setup.md의 「첫 규칙 묶음 발행」에
        있습니다.
      </p>
    </div>
    <p v-if="viewError" class="text-danger" role="alert">{{ viewError }}</p>
  </SectionCard>

  <SectionCard v-if="draft" title="초안">
    <template #actions>
      <div class="flex flex-wrap gap-2">
        <Button variant="outline" @click="openEditor(null)">
          <PlusIcon aria-hidden="true" />
          새 규칙
        </Button>
        <Button variant="outline" @click="uploadOpen = true">
          <UploadIcon aria-hidden="true" />
          규칙 파일 올리기
        </Button>
        <Button variant="secondary" :disabled="!changed" @click="discardDraft">초안 버리기</Button>
        <Button :disabled="!changed || !draftIsCurrent || previewing" @click="openPreview">
          {{ previewing ? '확인 중…' : '미리보기 후 발행' }}
        </Button>
      </div>
    </template>

    <p v-if="base" class="text-caption text-muted-foreground">
      바탕: {{ draft.baseVersion }} · 검사 버전 {{ base.checkRef }}. 고친 내용은 이 브라우저에만
      저장되고, 발행해야 AI와 배포 검사에 적용됩니다. 새로 추가한 규칙은 Jenkins 자동 검사 없이 AI
      안내만 합니다.
    </p>
    <p v-else class="text-caption text-muted-foreground">
      바탕: 없음(첫 묶음). 고친 내용은 이 브라우저에만 저장되고, 발행해야 AI와 배포 검사에
      적용됩니다. 검사 버전과 자동 검사 규칙은 미리보기에서 확인합니다.
    </p>
    <p v-if="!draftIsCurrent" class="text-danger" role="alert">
      이 초안의 바탕({{ draft.baseVersion ?? '없음' }})이 지금 적용 중인 버전({{
        overview?.currentVersion ?? '없음'
      }})이 아니라 발행할 수 없습니다. 초안을 버리고 다시 시작하세요.
    </p>
    <div v-if="draftError" class="flex flex-col gap-1 text-danger" role="alert">
      <p>{{ draftError }}</p>
      <ul v-if="fieldErrors.length" class="list-disc pl-5">
        <li v-for="field in fieldErrors" :key="field.field + field.reason">
          {{ field.field }}: {{ field.reason }}
        </li>
      </ul>
    </div>

    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>ID</TableHead>
          <TableHead>제목</TableHead>
          <TableHead>등급</TableHead>
          <TableHead>적용 앱</TableHead>
          <TableHead>배포 검사</TableHead>
          <TableHead>초안</TableHead>
          <TableHead class="text-right">작업</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableEmpty v-if="!rows.length" :colspan="7">규칙이 없습니다.</TableEmpty>
        <TableRow v-for="row in rows" :key="row.ruleId">
          <TableCell class="font-bold">{{ row.ruleId }}</TableCell>
          <TableCell>
            <span v-if="row.title">{{ row.title }}</span>
            <span v-else class="text-danger">형식 확인 필요</span>
            <span class="block text-caption text-muted-foreground">{{ row.path }}</span>
            <span v-if="row.movedFrom" class="block text-caption text-warning-soft-foreground">
              {{ row.movedFrom }}에서 폴더 옮김
            </span>
          </TableCell>
          <TableCell>
            <StatusBadge v-if="row.severity" :tone="SEVERITY[row.severity].tone">
              {{ SEVERITY[row.severity].label }}
            </StatusBadge>
          </TableCell>
          <TableCell>{{ row.appTypes.join(', ') }}</TableCell>
          <TableCell>
            <StatusBadge :tone="row.autoChecked ? 'success' : 'neutral'">
              {{ row.autoChecked ? '자동 검사' : 'AI 안내만' }}
            </StatusBadge>
          </TableCell>
          <TableCell>
            <StatusBadge v-if="row.state !== 'SAME'" :tone="ROW_STATE[row.state].tone">
              {{ ROW_STATE[row.state].label }}
            </StatusBadge>
          </TableCell>
          <TableCell class="text-right">
            <div v-if="row.state === 'DELETED'" class="flex justify-end">
              <Button variant="ghost" size="sm" @click="restoreFile(row.ruleId)">되살리기</Button>
            </div>
            <div v-else class="flex justify-end gap-1">
              <Button
                variant="ghost"
                size="sm"
                :aria-label="`${row.ruleId} 고치기`"
                @click="openEditor(row.path)"
              >
                <PencilIcon aria-hidden="true" />
              </Button>
              <Button
                variant="ghost"
                size="sm"
                :aria-label="`${row.ruleId} 삭제`"
                @click="removeFile(row.path)"
              >
                <Trash2Icon aria-hidden="true" />
              </Button>
            </div>
          </TableCell>
        </TableRow>
      </TableBody>
    </Table>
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

  <Dialog v-model:open="uploadOpen">
    <DialogContent class="sm:max-w-[560px]">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">규칙 파일 올리기</DialogTitle>
        <DialogDescription>
          올린 파일은 초안에만 들어갑니다. 같은 ID 규칙이 있으면 그 규칙을 바꿉니다.
        </DialogDescription>
      </DialogHeader>

      <section class="flex flex-col gap-2" aria-label=".md 파일 올리기">
        <h4 class="font-bold">.md 파일 고르기</h4>
        <div class="flex flex-wrap items-center gap-2">
          <Select v-model="uploadFolder">
            <SelectTrigger class="w-40" aria-label="넣을 폴더"><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem
                v-for="folder in UPLOAD_FOLDERS"
                :key="folder.value"
                :value="folder.value"
              >
                {{ folder.label }}
              </SelectItem>
            </SelectContent>
          </Select>
          <Button variant="outline" @click="fileInput?.click()">
            <FileTextIcon aria-hidden="true" />
            .md 파일 고르기
          </Button>
          <input
            ref="fileInput"
            type="file"
            accept=".md,text/markdown"
            multiple
            class="hidden"
            aria-label="규칙 파일 올리기"
            @change="uploadFiles"
          />
        </div>
        <ul class="text-caption text-muted-foreground">
          <li v-for="folder in UPLOAD_FOLDERS" :key="folder.value">
            <strong class="text-foreground">{{ folder.label }}</strong
            >: {{ folder.hint }}
          </li>
        </ul>
        <p class="text-caption text-muted-foreground">
          폴더를 고르면 올린 파일을 모두 그 폴더에 넣고, 같은 ID 규칙이 다른 폴더에 있으면 그 폴더로
          옮깁니다.
        </p>
      </section>

      <section class="flex flex-col gap-2" aria-label="폴더째 올리기">
        <h4 class="font-bold">폴더째 올리기</h4>
        <p class="text-caption text-muted-foreground">
          development-guardrail/policies처럼 common·frontend·backend 폴더를 담은 폴더를 고르면 각
          폴더의 G-xx.md를 그 폴더로 넣습니다. 그 밖의 파일과 형식이 틀린 파일은 건너뛰고 알려
          드립니다.
        </p>
        <Button variant="outline" class="self-start" @click="folderInput?.click()">
          <FolderOpenIcon aria-hidden="true" />
          폴더 고르기
        </Button>
        <input
          ref="folderInput"
          type="file"
          webkitdirectory
          multiple
          class="hidden"
          aria-label="규칙 폴더 올리기"
          @change="uploadFolderTree"
        />
      </section>
    </DialogContent>
  </Dialog>

  <RulePreviewDialog
    v-model:open="previewOpen"
    :preview="preview"
    :publishing="publishing"
    :can-publish="draftIsCurrent"
    :moves="moves"
    @publish="publishConfirmOpen = true"
  />

  <AlertDialog v-model:open="publishConfirmOpen">
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">규칙 묶음 발행</AlertDialogTitle>
        <AlertDialogDescription>
          {{ preview?.policySetVersion }}으로 발행하고 현재 버전으로 바꿉니다. AI는 바로 새 규칙을
          받고, 다음 배포 요청부터 Jenkins가 검사 버전 {{ preview?.checkRef }}로 판정합니다. 발행한
          버전은 고치거나 지울 수 없고, 필요하면 이전 버전으로 되돌립니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel :disabled="publishing">취소</AlertDialogCancel>
        <Button :disabled="publishing" @click="publish">
          {{ publishing ? '발행 중…' : '발행' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>

  <AlertDialog
    :open="rollbackTarget !== null"
    @update:open="(open: boolean) => !open && (rollbackTarget = null)"
  >
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">이 버전으로 롤백</AlertDialogTitle>
        <AlertDialogDescription>
          현재 버전을 {{ rollbackTarget?.policySetVersion }}(검사 버전
          {{ rollbackTarget?.checkRef }})으로 바꿉니다. AI는 다음 get_rules·get_rule 조회부터 이
          버전의 규칙을 받고, 다음 배포 요청부터 Jenkins는 검사 버전
          {{ rollbackTarget?.checkRef }}로 판정합니다. 새 버전을 만들지 않고, 지금 버전
          {{ overview?.currentVersion }}도 지우지 않습니다. 작성 중인 초안은 바탕이 달라져 발행할 수
          없게 됩니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel :disabled="rollingBack">취소</AlertDialogCancel>
        <Button variant="destructive" :disabled="rollingBack" @click="rollback">
          {{ rollingBack ? '바꾸는 중…' : '롤백' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>

  <RuleVersionDialog
    :open="viewing !== null"
    :bundle="viewing"
    :current="viewingCurrent"
    @update:open="(open: boolean) => !open && (viewing = null)"
    @rollback="viewing && (rollbackTarget = viewing)"
    @delete="viewing && (deleteTarget = viewing.policySetVersion)"
    @draft="requestVersionDraft"
  />

  <AlertDialog
    :open="deleteTarget !== null"
    @update:open="(open: boolean) => !open && (deleteTarget = null)"
  >
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">규칙 묶음 버전 삭제</AlertDialogTitle>
        <AlertDialogDescription>
          {{ deleteTarget }}의 규칙 파일을 지웁니다. 버전 목록과 롤백에서 사라지고, 지난 배포 결과에
          남은 이 버전이나 AI가 이 버전을 지정해 get_rule을 부르면 찾을 수 없습니다. 지운 버전
          이름은 다시 쓰지 않습니다. 현재 적용 중인 버전은 지울 수 없습니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel :disabled="deleting">취소</AlertDialogCancel>
        <Button variant="destructive" :disabled="deleting" @click="deleteVersion">
          {{ deleting ? '지우는 중…' : '삭제' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>

  <AlertDialog
    :open="draftSource !== null"
    @update:open="(open: boolean) => !open && (draftSource = null)"
  >
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">이 버전으로 초안 만들기</AlertDialogTitle>
        <AlertDialogDescription>
          지금 초안에 고친 내용이 있습니다. {{ draftSource?.policySetVersion }}의 규칙으로 초안을
          덮어쓰면 고친 내용은 사라집니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel>취소</AlertDialogCancel>
        <Button variant="destructive" @click="draftSource && draftFromVersion(draftSource)">
          덮어쓰기
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
