<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CheckCircle2Icon, PencilIcon, PlusIcon, Trash2Icon, XIcon } from '@lucide/vue'
import { ApiError, errorMessage } from '@/api/client'
import {
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  createDataSource,
  deleteDataSource,
  getDataSources,
  isDataSourceKeyRequired,
  updateDataSource,
  type DataSource,
  type DataSourcePermission,
  type DataSourceTarget,
} from '@/api/dataSource'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import { Checkbox } from '@/components/ui/checkbox'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Textarea } from '@/components/ui/textarea'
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
import StatusBadge from '@/components/common/StatusBadge.vue'

// 배포 포털 「데이터 소스」에서 옮긴 화면입니다(S15P31A406-306).

// 서버(DataSourceRequest)와 같은 길이 제한
const KEY_MAX_LENGTH = 255
const DISPLAY_NAME_MAX_LENGTH = 100
const DESCRIPTION_MAX_LENGTH = 2000

const TARGETS = Object.keys(DATA_SOURCE_TARGET_LABELS) as DataSourceTarget[]
const PERMISSIONS = Object.keys(DATA_SOURCE_PERMISSION_LABELS) as DataSourcePermission[]

const dataSources = ref<DataSource[]>([])
const loaded = ref(false)
const loadError = ref<string | null>(null)
const notice = ref<string | null>(null)
const conflict = ref<string | null>(null)

async function load() {
  try {
    dataSources.value = await getDataSources()
    loadError.value = null
  } catch (error) {
    loadError.value = errorMessage(error)
  } finally {
    loaded.value = true
  }
}

onMounted(load)

// 등록 · 수정 대화상자. 열 때마다 고칠 데이터 소스의 값(등록이면 빈 값)으로 다시 채웁니다.
type FormField = 'key' | 'permissions' | 'displayName'
const formOpen = ref(false)
const editing = ref<DataSource | null>(null)
const target = ref<DataSourceTarget>('ATHENA_TABLE')
const key = ref('')
const permissions = ref<DataSourcePermission[]>([])
const displayName = ref('')
const description = ref('')
const submitting = ref(false)
const invalidFields = ref<Set<FormField>>(new Set())
const formError = ref<string | null>(null)

const keyLabel = computed(() => (target.value === 'OBJECT_STORAGE' ? '버킷' : '테이블명'))
// 공용 PostgreSQL에 앱 전용 DB 권한만 주면 테이블명을 비워 둘 수 있습니다.
const keyRequired = computed(() => isDataSourceKeyRequired(target.value, permissions.value))
const keyPlaceholder = computed(() =>
  target.value === 'OBJECT_STORAGE' ? '예: gscode-report-bucket' : '예: sales.daily_sales',
)

function openForm(source: DataSource | null) {
  editing.value = source
  target.value = source?.target ?? 'ATHENA_TABLE'
  key.value = source?.key ?? ''
  permissions.value = [...(source?.permissions ?? [])]
  displayName.value = source?.displayName ?? ''
  description.value = source?.description ?? ''
  invalidFields.value = new Set()
  formError.value = null
  notice.value = null
  conflict.value = null
  formOpen.value = true
}

function onFormOpen(open: boolean) {
  if (!open && !submitting.value) formOpen.value = false
}

function selectTarget(value: unknown) {
  const next = TARGETS.find((item) => item === value)
  if (next) target.value = next
}

function togglePermission(permission: DataSourcePermission, checked: boolean | 'indeterminate') {
  permissions.value =
    checked === true
      ? [...permissions.value, permission]
      : permissions.value.filter((value) => value !== permission)
}

function validate(): boolean {
  const invalid = new Set<FormField>()
  if (keyRequired.value && key.value.trim() === '') invalid.add('key')
  if (permissions.value.length === 0) invalid.add('permissions')
  if (displayName.value.trim() === '') invalid.add('displayName')
  invalidFields.value = invalid
  if (invalid.has('permissions') && invalid.size === 1) {
    formError.value = '세부 권한을 하나 이상 골라 주세요.'
  } else if (invalid.size > 0) {
    formError.value = '표시 항목을 모두 입력해 주세요.'
  }
  return invalid.size === 0
}

async function submit() {
  if (submitting.value) return
  formError.value = null
  if (!validate()) return
  submitting.value = true
  const body = {
    target: target.value,
    key: key.value.trim() || null,
    // 서버와 같은 순서로 보냅니다.
    permissions: PERMISSIONS.filter((permission) => permissions.value.includes(permission)),
    displayName: displayName.value.trim(),
    description: description.value.trim() || null,
  }
  const source = editing.value
  try {
    const saved = source
      ? await updateDataSource(source.dataSourceId, body)
      : await createDataSource(body)
    notice.value = `${saved.displayName}을(를) ${source ? '수정' : '등록'}했습니다.`
    formOpen.value = false
    await load()
  } catch (error) {
    // 같은 테이블명·버킷(ERR-DS-02 · 04, 409)은 입력을 고쳐야 하므로 창을 닫지 않고 이유를 보여 줍니다.
    formError.value = errorMessage(
      error,
      '데이터 소스를 찾을 수 없습니다. 목록을 새로고침해 주세요.',
    )
  } finally {
    submitting.value = false
  }
}

// 삭제 확인
const deleting = ref<DataSource | null>(null)
const deleteSubmitting = ref(false)
const deleteError = ref<string | null>(null)

function openDelete(source: DataSource) {
  deleting.value = source
  deleteError.value = null
  notice.value = null
  conflict.value = null
}

function onDeleteOpen(open: boolean) {
  if (!open && !deleteSubmitting.value) deleting.value = null
}

async function confirmDelete() {
  const source = deleting.value
  if (!source || deleteSubmitting.value) return
  deleteSubmitting.value = true
  deleteError.value = null
  try {
    await deleteDataSource(source.dataSourceId)
    notice.value = `${source.displayName}을(를) 삭제했습니다.`
    deleting.value = null
    await load()
  } catch (error) {
    // 쓰고 있는 데이터 소스(ERR-DS-03, 409)는 대화상자를 닫고 위쪽에 알린 뒤 다시 불러옵니다(api.md §4).
    if (error instanceof ApiError && error.status === 409) {
      deleting.value = null
      conflict.value = error.message
      await load()
      return
    }
    deleteError.value = errorMessage(
      error,
      '이미 삭제된 데이터 소스입니다. 목록을 새로고침해 주세요.',
    )
  } finally {
    deleteSubmitting.value = false
  }
}
</script>

<template>
  <PageHeader title="데이터 소스">
    <template #description>
      <p class="text-caption text-muted-foreground">
        현업자가 프로젝트 등록과 공개 요청에서 고를 수 있는 데이터 소스를 관리합니다.
      </p>
    </template>
    <template #actions>
      <Button @click="openForm(null)">
        <PlusIcon aria-hidden="true" />
        데이터 소스 등록
      </Button>
    </template>
  </PageHeader>

  <p
    v-if="notice"
    class="flex items-start gap-3 rounded-lg bg-success-soft px-4 py-3 text-success-soft-foreground"
    role="status"
  >
    <CheckCircle2Icon class="mt-0.5 size-4 shrink-0" aria-hidden="true" />
    <span class="flex-1">{{ notice }}</span>
    <Button variant="ghost" size="icon-xs" aria-label="완료 알림 닫기" @click="notice = null">
      <XIcon aria-hidden="true" />
    </Button>
  </p>
  <p
    v-if="conflict"
    class="rounded-lg bg-danger-soft px-4 py-3 text-danger-soft-foreground"
    role="alert"
  >
    {{ conflict }}
  </p>
  <p v-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

  <SectionCard v-else-if="loaded" body-class="p-0">
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>표시명</TableHead>
          <TableHead>종류</TableHead>
          <TableHead>테이블명 · 버킷</TableHead>
          <TableHead>세부 권한</TableHead>
          <TableHead><span class="sr-only">작업</span></TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow v-for="source in dataSources" :key="source.dataSourceId">
          <TableCell class="max-w-[320px]">
            <b class="font-bold">{{ source.displayName }}</b>
            <div
              v-if="source.description"
              class="truncate text-caption text-muted-foreground"
              :title="source.description"
            >
              {{ source.description }}
            </div>
          </TableCell>
          <TableCell>{{ DATA_SOURCE_TARGET_LABELS[source.target] }}</TableCell>
          <TableCell class="text-caption">
            <!-- 테이블명 없는 앱 전용 DB는 플랫폼이 앱마다 DB를 만듭니다. -->
            {{
              source.key ??
              (isDataSourceKeyRequired(source.target, source.permissions) ? '-' : '앱 전용')
            }}
          </TableCell>
          <TableCell>
            <div class="flex flex-wrap gap-1">
              <StatusBadge
                v-for="permission in source.permissions"
                :key="permission"
                tone="neutral"
              >
                {{ DATA_SOURCE_PERMISSION_LABELS[permission] }}
              </StatusBadge>
            </div>
          </TableCell>
          <TableCell class="text-right whitespace-nowrap">
            <Button
              variant="ghost"
              size="icon-sm"
              :aria-label="`${source.displayName} 수정`"
              @click="openForm(source)"
            >
              <PencilIcon aria-hidden="true" />
            </Button>
            <Button
              variant="ghost"
              size="icon-sm"
              :aria-label="`${source.displayName} 삭제`"
              @click="openDelete(source)"
            >
              <Trash2Icon aria-hidden="true" />
            </Button>
          </TableCell>
        </TableRow>
        <SkeletonTableRows v-if="!loaded" :columns="5" label="데이터 소스를 불러오는 중" />
        <TableEmpty v-else-if="dataSources.length === 0" :colspan="5">
          등록한 데이터 소스가 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>
  </SectionCard>

  <Dialog :open="formOpen" @update:open="onFormOpen">
    <DialogContent class="sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">
          {{ editing ? '데이터 소스 수정' : '데이터 소스 등록' }}
        </DialogTitle>
        <DialogDescription>
          현업자는 프로젝트 등록과 공개 요청에서 여기 등록한 데이터 소스만 고를 수 있습니다.
        </DialogDescription>
      </DialogHeader>

      <form id="data-source-form" class="flex flex-col gap-5" novalidate @submit.prevent="submit">
        <fieldset class="flex flex-col gap-2">
          <legend class="mb-2 font-bold">종류</legend>
          <RadioGroup
            :model-value="target"
            class="flex flex-wrap gap-2"
            aria-label="종류"
            @update:model-value="selectTarget"
          >
            <label
              v-for="value in TARGETS"
              :key="value"
              :for="`data-source-target-${value}`"
              :class="
                cn(
                  'flex cursor-pointer items-center gap-2 rounded-lg px-3 py-2 ring-1 ring-border ring-inset',
                  target === value && 'bg-primary/5 ring-2 ring-primary',
                )
              "
            >
              <RadioGroupItem :id="`data-source-target-${value}`" :value="value" />
              {{ DATA_SOURCE_TARGET_LABELS[value] }}
            </label>
          </RadioGroup>
        </fieldset>

        <div class="flex flex-col gap-2">
          <label for="data-source-key" class="font-bold">
            {{ keyLabel }}
            <span v-if="!keyRequired" class="text-caption font-normal text-muted-foreground">
              선택
            </span>
          </label>
          <Input
            id="data-source-key"
            v-model="key"
            :maxlength="KEY_MAX_LENGTH"
            :placeholder="keyPlaceholder"
            :aria-invalid="invalidFields.has('key') || undefined"
            :aria-describedby="keyRequired ? undefined : 'data-source-key-hint'"
          />
          <p
            v-if="!keyRequired"
            id="data-source-key-hint"
            class="text-caption text-muted-foreground"
          >
            앱 전용 DB는 플랫폼이 앱마다 따로 만들므로 테이블명을 비워 둘 수 있습니다.
          </p>
        </div>

        <fieldset class="flex flex-col gap-2">
          <legend class="mb-2 font-bold">
            세부 권한
            <span class="text-caption font-normal text-muted-foreground">하나 이상</span>
          </legend>
          <div class="flex flex-wrap gap-x-5 gap-y-2">
            <div
              v-for="permission in PERMISSIONS"
              :key="permission"
              class="flex items-center gap-2"
            >
              <Checkbox
                :id="`data-source-permission-${permission}`"
                :model-value="permissions.includes(permission)"
                :aria-invalid="invalidFields.has('permissions') || undefined"
                @update:model-value="togglePermission(permission, $event)"
              />
              <label :for="`data-source-permission-${permission}`" class="cursor-pointer">
                {{ DATA_SOURCE_PERMISSION_LABELS[permission] }}
              </label>
            </div>
          </div>
        </fieldset>

        <div class="flex flex-col gap-2">
          <label for="data-source-display-name" class="font-bold">
            표시명
            <span class="text-caption font-normal text-muted-foreground">
              현업자가 고를 때 보는 이름
            </span>
          </label>
          <Input
            id="data-source-display-name"
            v-model="displayName"
            :maxlength="DISPLAY_NAME_MAX_LENGTH"
            placeholder="예: 일별 판매 실적"
            :aria-invalid="invalidFields.has('displayName') || undefined"
          />
        </div>

        <div class="flex flex-col gap-2">
          <label for="data-source-description" class="font-bold">
            설명 <span class="text-caption font-normal text-muted-foreground">선택</span>
          </label>
          <Textarea
            id="data-source-description"
            v-model="description"
            :maxlength="DESCRIPTION_MAX_LENGTH"
            class="min-h-20"
          />
        </div>

        <p v-if="formError" role="alert" class="text-danger">{{ formError }}</p>
      </form>

      <DialogFooter>
        <Button variant="secondary" :disabled="submitting" @click="formOpen = false">취소</Button>
        <Button type="submit" form="data-source-form" :disabled="submitting">
          {{ editing ? '저장' : '등록' }}
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>

  <AlertDialog :open="deleting !== null" @update:open="onDeleteOpen">
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">
          {{ deleting?.displayName }}을(를) 삭제할까요?
        </AlertDialogTitle>
        <AlertDialogDescription>
          삭제하면 프로젝트 등록과 공개 요청에서 더 이상 고를 수 없습니다. 앱이나 공개 요청에서 쓰고
          있는 데이터 소스는 삭제할 수 없습니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <p v-if="deleteError" role="alert" class="text-danger">{{ deleteError }}</p>
      <AlertDialogFooter>
        <AlertDialogCancel variant="secondary" :disabled="deleteSubmitting">취소</AlertDialogCancel>
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
        <Button variant="destructive" :disabled="deleteSubmitting" @click="confirmDelete">
          {{ deleteSubmitting ? '삭제 중…' : '삭제' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
