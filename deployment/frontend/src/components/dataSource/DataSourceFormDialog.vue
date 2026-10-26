<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { DataSource, DataSourcePermission, DataSourceTarget } from '@/api/dataSource'
import {
  createDataSource,
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  isDataSourceKeyRequired,
  updateDataSource,
} from '@/api/dataSource'
import { ApiError } from '@/api/http'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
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

const props = defineProps<{
  /** 고칠 데이터 소스. null이면 새로 등록합니다. */
  dataSource: DataSource | null
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  saved: [dataSource: DataSource]
}>()

// 서버(DataSourceRequest)와 같은 길이 제한
const KEY_MAX_LENGTH = 255
const DISPLAY_NAME_MAX_LENGTH = 100
const DESCRIPTION_MAX_LENGTH = 2000

const TARGETS = Object.keys(DATA_SOURCE_TARGET_LABELS) as DataSourceTarget[]
const PERMISSIONS = Object.keys(DATA_SOURCE_PERMISSION_LABELS) as DataSourcePermission[]

const target = ref<DataSourceTarget>('ATHENA_TABLE')
const key = ref('')
const permissions = ref<DataSourcePermission[]>([])
const displayName = ref('')
const description = ref('')
const submitting = ref(false)
const invalidFields = ref<Set<'key' | 'permissions' | 'displayName'>>(new Set())
const errorMessage = ref('')

const isEdit = computed(() => props.dataSource !== null)
const keyLabel = computed(() => (target.value === 'OBJECT_STORAGE' ? '버킷' : '테이블명'))
// 공용 PostgreSQL에 앱 전용 테이블 권한만 주면 테이블명을 비워 둘 수 있습니다.
const keyRequired = computed(() => isDataSourceKeyRequired(target.value, permissions.value))
const keyPlaceholder = computed(() =>
  target.value === 'OBJECT_STORAGE' ? '예: gscode-report-bucket' : '예: sales.daily_sales',
)

// 열 때마다 고칠 데이터 소스의 값(등록이면 빈 값)으로 다시 채웁니다.
watch(open, (isOpen) => {
  if (!isOpen) {
    return
  }
  const source = props.dataSource
  target.value = source?.target ?? 'ATHENA_TABLE'
  key.value = source?.key ?? ''
  permissions.value = [...(source?.permissions ?? [])]
  displayName.value = source?.displayName ?? ''
  description.value = source?.description ?? ''
  invalidFields.value = new Set()
  errorMessage.value = ''
})

function togglePermission(permission: DataSourcePermission, checked: boolean | 'indeterminate') {
  permissions.value =
    checked === true
      ? [...permissions.value, permission]
      : permissions.value.filter((value) => value !== permission)
}

function validate(): boolean {
  const invalid = new Set<'key' | 'permissions' | 'displayName'>()
  if (keyRequired.value && key.value.trim() === '') invalid.add('key')
  if (permissions.value.length === 0) invalid.add('permissions')
  if (displayName.value.trim() === '') invalid.add('displayName')
  invalidFields.value = invalid
  if (invalid.has('permissions') && invalid.size === 1) {
    errorMessage.value = '세부 권한을 하나 이상 골라 주세요.'
  } else if (invalid.size > 0) {
    errorMessage.value = '표시 항목을 모두 입력해 주세요.'
  }
  return invalid.size === 0
}

async function submit() {
  if (submitting.value) {
    return
  }
  errorMessage.value = ''
  if (!validate()) {
    return
  }

  submitting.value = true
  const body = {
    target: target.value,
    key: key.value.trim() || null,
    // 서버와 같은 순서로 보냅니다.
    permissions: PERMISSIONS.filter((permission) => permissions.value.includes(permission)),
    displayName: displayName.value.trim(),
    description: description.value.trim() || null,
  }
  try {
    const saved = props.dataSource
      ? await updateDataSource(props.dataSource.dataSourceId, body)
      : await createDataSource(body)
    emit('saved', saved)
    open.value = false
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError ? error.message : '저장하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="text-body sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">
          {{ isEdit ? '데이터 소스 수정' : '데이터 소스 등록' }}
        </DialogTitle>
        <DialogDescription class="text-caption">
          현업자는 프로젝트 등록과 공개 요청에서 여기 등록한 데이터 소스만 고를 수 있습니다.
        </DialogDescription>
      </DialogHeader>

      <form id="data-source-form" class="flex flex-col gap-5" novalidate @submit.prevent="submit">
        <fieldset class="flex flex-col gap-2">
          <legend class="mb-2 font-bold">종류</legend>
          <RadioGroup v-model="target" class="flex flex-wrap gap-2">
            <label
              v-for="value in TARGETS"
              :key="value"
              :for="`data-source-target-${value}`"
              :class="
                cn(
                  'flex cursor-pointer items-center gap-2 rounded-lg border px-3 py-2',
                  target === value && 'border-primary bg-primary/5',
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
            class="h-10 text-body"
          />
          <p
            v-if="!keyRequired"
            id="data-source-key-hint"
            class="text-caption text-muted-foreground"
          >
            앱 전용 테이블은 앱이 직접 만들므로 테이블명을 비워 둘 수 있습니다.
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
            class="h-10 text-body"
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
            class="min-h-20 text-body"
          />
        </div>

        <p v-if="errorMessage" role="alert" class="text-caption text-danger">
          {{ errorMessage }}
        </p>
      </form>

      <DialogFooter>
        <Button variant="outline" @click="open = false">취소</Button>
        <Button type="submit" form="data-source-form" :disabled="submitting">
          {{ isEdit ? '저장' : '등록' }}
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
