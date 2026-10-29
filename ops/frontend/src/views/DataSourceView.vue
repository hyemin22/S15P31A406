<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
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
import type { XTableColumn } from '@/components/x'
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

const targetItems = TARGETS.map((value) => ({ value, text: DATA_SOURCE_TARGET_LABELS[value] }))
const permissionItems = PERMISSIONS.map((value) => ({
  value,
  text: DATA_SOURCE_PERMISSION_LABELS[value],
}))

// 빠진 항목은 x-form 검사로 입력칸에 오류 표시(aria-invalid)를 붙입니다. 표시는 다음 제출 때 다시 정합니다.
const formRef = ref<{ validate: () => boolean } | null>(null)
const FIELD_REQUIRED_MESSAGE = '필수 입력 항목입니다.'

function invalidRule(field: FormField) {
  return () => (invalidFields.value.has(field) ? FIELD_REQUIRED_MESSAGE : true)
}

function validate(): boolean {
  const invalid = new Set<FormField>()
  if (keyRequired.value && key.value.trim() === '') invalid.add('key')
  if (permissions.value.length === 0) invalid.add('permissions')
  if (displayName.value.trim() === '') invalid.add('displayName')
  invalidFields.value = invalid
  formRef.value?.validate()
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

const COLUMNS: XTableColumn[] = [
  { key: 'displayName', label: '표시명', width: '320px' },
  { key: 'target', label: '종류', nowrap: true },
  { key: 'key', label: '테이블명 · 버킷' },
  { key: 'permissions', label: '세부 권한' },
  { key: 'actions', label: '작업', align: 'right', nowrap: true },
]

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
      <p>현업자가 프로젝트 등록과 공개 요청에서 고를 수 있는 데이터 소스를 관리합니다.</p>
    </template>
    <template #actions>
      <x-button
        shape="solid"
        color="primary"
        icon="plus"
        text="데이터 소스 등록"
        @click="openForm(null)"
      />
    </template>
  </PageHeader>

  <p v-if="notice" class="ds-notice ds-notice--success" role="status">
    <x-icon icon="check-circle" size="sm" class="ds-notice__icon" />
    <span class="hp-grow">{{ notice }}</span>
    <x-icon-button
      icon="x-close"
      shape="borderless"
      size="xsmall"
      label="완료 알림 닫기"
      @click="notice = null"
    />
  </p>
  <p v-if="conflict" class="ds-notice ds-notice--error" role="alert">
    {{ conflict }}
  </p>
  <p v-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>

  <SectionCard v-else-if="loaded">
    <x-table
      :columns="COLUMNS"
      :rows="dataSources"
      row-key="dataSourceId"
      caption="데이터 소스 목록"
      empty-text="등록한 데이터 소스가 없습니다."
    >
      <template #cell-displayName="{ row }">
        <b class="hp-fw--bold">{{ row.displayName }}</b>
        <div
          v-if="row.description"
          class="ds-table__description hp-truncate x-fc--secondary"
          :title="row.description"
        >
          {{ row.description }}
        </div>
      </template>
      <template #cell-target="{ row }">
        {{ DATA_SOURCE_TARGET_LABELS[row.target as DataSourceTarget] }}
      </template>
      <template #cell-key="{ row }">
        <!-- 테이블명 없는 앱 전용 DB는 플랫폼이 앱마다 DB를 만듭니다. -->
        {{ row.key ?? (isDataSourceKeyRequired(row.target, row.permissions) ? '-' : '앱 전용') }}
      </template>
      <template #cell-permissions="{ row }">
        <x-box auto-layout="row" wrap contents-gap="xsmall">
          <StatusBadge
            v-for="permission in row.permissions as DataSourcePermission[]"
            :key="permission"
            tone="neutral"
          >
            {{ DATA_SOURCE_PERMISSION_LABELS[permission] }}
          </StatusBadge>
        </x-box>
      </template>
      <template #header-actions><span class="sr-only">작업</span></template>
      <template #cell-actions="{ row }">
        <x-box auto-layout="row" justify="end" contents-gap="xsmall">
          <x-icon-button
            icon="edit-01"
            shape="borderless"
            size="small"
            :label="`${row.displayName} 수정`"
            @click="openForm(row)"
          />
          <x-icon-button
            icon="trash-01"
            shape="borderless"
            size="small"
            :label="`${row.displayName} 삭제`"
            @click="openDelete(row)"
          />
        </x-box>
      </template>
    </x-table>
  </SectionCard>

  <x-modal
    :open="formOpen"
    :title="editing ? '데이터 소스 수정' : '데이터 소스 등록'"
    size="medium"
    @update:open="onFormOpen"
  >
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        현업자는 프로젝트 등록과 공개 요청에서 여기 등록한 데이터 소스만 고를 수 있습니다.
      </p>

      <x-form id="data-source-form" ref="formRef" @submit="submit">
        <x-form-item label="종류">
          <x-radio-field
            :model-value="target"
            :items="targetItems"
            aria-label="종류"
            @update:model-value="selectTarget"
          />
        </x-form-item>

        <x-form-item>
          <template #label>
            {{ keyLabel }}
            <span v-if="!keyRequired" class="ds-form__optional">선택</span>
          </template>
          <!-- 테이블명이 필수에서 선택으로 바뀌면 입력칸을 새로 그려 지난 오류 대신 도움말을 보여 줍니다. -->
          <x-text-field
            :key="keyRequired ? 'key-required' : 'key-optional'"
            v-model="key"
            name="key"
            :maxlength="KEY_MAX_LENGTH"
            :placeholder="keyPlaceholder"
            :rules="invalidRule('key')"
            :helper-text="
              keyRequired
                ? undefined
                : '앱 전용 DB는 플랫폼이 앱마다 따로 만들므로 테이블명을 비워 둘 수 있습니다.'
            "
          />
        </x-form-item>

        <x-form-item>
          <template #label>
            세부 권한
            <span class="ds-form__optional">하나 이상</span>
          </template>
          <x-checkbox-field
            v-model="permissions"
            :items="permissionItems"
            :rules="invalidRule('permissions')"
          />
        </x-form-item>

        <x-form-item>
          <template #label>
            표시명
            <span class="ds-form__optional">현업자가 고를 때 보는 이름</span>
          </template>
          <x-text-field
            v-model="displayName"
            name="displayName"
            :maxlength="DISPLAY_NAME_MAX_LENGTH"
            placeholder="예: 일별 판매 실적"
            :rules="invalidRule('displayName')"
          />
        </x-form-item>

        <x-form-item>
          <template #label>설명 <span class="ds-form__optional">선택</span></template>
          <x-text-area
            v-model="description"
            name="description"
            :rows="3"
            :maxlength="DESCRIPTION_MAX_LENGTH"
          />
        </x-form-item>
      </x-form>

      <p v-if="formError" role="alert" class="x-fc--error">{{ formError }}</p>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="submitting" @click="formOpen = false" />
      <x-button
        type="submit"
        form="data-source-form"
        shape="solid"
        color="primary"
        :text="editing ? '저장' : '등록'"
        :disabled="submitting"
      />
    </template>
  </x-modal>

  <x-modal
    :open="deleting !== null"
    alert
    :closable="false"
    :title="`${deleting?.displayName}을(를) 삭제할까요?`"
    size="medium"
    @update:open="onDeleteOpen"
  >
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        삭제하면 프로젝트 등록과 공개 요청에서 더 이상 고를 수 없습니다. 앱이나 공개 요청에서 쓰고
        있는 데이터 소스는 삭제할 수 없습니다.
      </p>
      <p v-if="deleteError" role="alert" class="x-fc--error">{{ deleteError }}</p>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="deleteSubmitting" @click="onDeleteOpen(false)" />
      <!-- 실패하면 창을 닫지 않고 이유를 보여 줍니다. -->
      <x-button
        shape="solid"
        color="error"
        :text="deleteSubmitting ? '삭제 중…' : '삭제'"
        :disabled="deleteSubmitting"
        @click="confirmDelete"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.ds-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
}
.ds-notice__icon {
  margin-top: var(--x-spacing-2xs);
}
.ds-notice--success {
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-badge-success-fg);
}
.ds-notice--error {
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.ds-table__description {
  max-width: 320px;
}
.ds-form__optional {
  margin-left: var(--x-spacing-xs);
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  font-weight: 400;
}
</style>
