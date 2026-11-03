<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import {
  DATA_SCHEMA_FORMAT_LABELS,
  DATA_SCHEMA_MAX_BYTES,
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  createDataSource,
  deleteDataSource,
  detectDataSchemaFormat,
  getDataSource,
  getDataSources,
  isDataSourceKeyRequired,
  updateDataSource,
  type DataSchemaFormat,
  type DataSource,
  type DataSourcePermission,
  type DataSourceTarget,
} from '@/api/dataSource'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 배포 포털 「데이터 소스」에서 옮긴 화면입니다(S15P31A406-306).

// 서버(DataSourceRequest)와 같은 길이 제한. 오브젝트 스토리지는 버킷(63자)·경로(1024바이트)를 함께 받습니다.
const TABLE_KEY_MAX_LENGTH = 255
const OBJECT_KEY_MAX_LENGTH = 1100
const DISPLAY_NAME_MAX_LENGTH = 100
const DESCRIPTION_MAX_LENGTH = 2000

const TARGETS = Object.keys(DATA_SOURCE_TARGET_LABELS) as DataSourceTarget[]
const PERMISSIONS = Object.keys(DATA_SOURCE_PERMISSION_LABELS) as DataSourcePermission[]
const FORMATS = Object.keys(DATA_SCHEMA_FORMAT_LABELS) as DataSchemaFormat[]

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
type FormField = 'key' | 'permissions' | 'displayName' | 'dataSchema'
const formOpen = ref(false)
const editing = ref<DataSource | null>(null)
const target = ref<DataSourceTarget>('ATHENA_TABLE')
const key = ref('')
const permissions = ref<DataSourcePermission[]>([])
const displayName = ref('')
const description = ref('')
const dataSchema = ref('')
// 관리자가 고른 형식. null이면 원문으로 판별한 형식을 씁니다.
const chosenFormat = ref<DataSchemaFormat | null>(null)
const submitting = ref(false)
// 수정할 때 데이터 모양 원문을 상세(DS-05)로 읽는 동안이나 읽지 못했으면 저장하지 않습니다.
// 빈 원문으로 저장하면 서버에 있던 원문이 지워집니다.
const detailLoading = ref(false)
const detailFailed = ref(false)
let detailRequest = 0
const fieldErrors = ref<Partial<Record<FormField, string>>>({})
const formError = ref<string | null>(null)

const isObjectStorage = computed(() => target.value === 'OBJECT_STORAGE')
const keyLabel = computed(() => (isObjectStorage.value ? '버킷·경로' : '테이블명'))
const keyMaxLength = computed(() =>
  isObjectStorage.value ? OBJECT_KEY_MAX_LENGTH : TABLE_KEY_MAX_LENGTH,
)
// 공용 PostgreSQL에 앱 전용 DB 권한만 주면 테이블명을 비워 둘 수 있습니다.
const keyRequired = computed(() => isDataSourceKeyRequired(target.value, permissions.value))
// 테이블명이 있는 공용 PostgreSQL은 공용 데이터 DB의 테이블입니다(ADR 0041). 앱 전용 DB 권한이 섞이면 이전 방식이라 빼고 봅니다.
// 공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 받습니다.
const isSharedDataTable = computed(
  () =>
    target.value === 'SHARED_RDBMS' &&
    keyRequired.value &&
    !permissions.value.includes('PRIVATE_APP_TABLE'),
)
const keyPlaceholder = computed(() => {
  if (isObjectStorage.value) return '예: gscode-report-bucket/news/'
  return isSharedDataTable.value ? '예: station_sales' : '예: sales.daily_sales'
})
const keyHelperText = computed(() => {
  if (!keyRequired.value) {
    return '앱 전용 DB는 플랫폼이 앱마다 따로 만들므로 테이블명을 비워 둘 수 있습니다.'
  }
  if (isSharedDataTable.value) {
    return '공용 데이터 DB에 있는 테이블 이름(스키마 public)을 그대로 적습니다. 공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고르고, 공개 승인된 앱만 읽습니다.'
  }
  // Athena·오브젝트 스토리지는 회사 데이터 버킷 안이어야 공개 승인된 앱에 권한이 갑니다(ADR 0043).
  if (target.value === 'ATHENA_TABLE') {
    return 'Glue 데이터 카탈로그의 테이블 이름(테이블 또는 DB.테이블)을 적습니다. Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고르고, 공개 승인된 앱만 읽습니다.'
  }
  if (isObjectStorage.value) {
    return '회사 데이터 버킷 안의 경로를 적습니다(끝이 /이면 그 폴더 전체). 공개 승인된 앱만 고른 세부 권한대로 읽고 씁니다.'
  }
  return undefined
})

const hasDataSchema = computed(() => dataSchema.value.trim() !== '')
const detectedFormat = computed(() =>
  hasDataSchema.value ? detectDataSchemaFormat(dataSchema.value) : null,
)
const dataSchemaFormat = computed<DataSchemaFormat | null>(() =>
  hasDataSchema.value ? (chosenFormat.value ?? detectedFormat.value) : null,
)
const formatItems = FORMATS.map((value) => ({ value, text: DATA_SCHEMA_FORMAT_LABELS[value] }))

function selectFormat(value: unknown) {
  const next = FORMATS.find((item) => item === value)
  if (!next) return
  // 판별한 형식을 다시 고르면 자동 판별로 돌아갑니다.
  chosenFormat.value = next === detectedFormat.value ? null : next
}

function fillForm(source: DataSource | null, schema: string | null) {
  target.value = source?.target ?? 'ATHENA_TABLE'
  key.value = source?.key ?? ''
  permissions.value = [...(source?.permissions ?? [])]
  displayName.value = source?.displayName ?? ''
  description.value = source?.description ?? ''
  dataSchema.value = schema ?? ''
  // 저장된 형식이 판별 결과와 다르면 관리자가 고른 것으로 봅니다.
  const saved = source?.dataSchemaFormat ?? null
  chosenFormat.value = saved && schema && saved !== detectDataSchemaFormat(schema) ? saved : null
}

async function openForm(source: DataSource | null) {
  editing.value = source
  fillForm(source, null)
  fieldErrors.value = {}
  formError.value = null
  notice.value = null
  conflict.value = null
  formOpen.value = true
  // 창을 닫고 다른 데이터 소스를 열면 앞 요청의 응답·완료는 버립니다.
  const request = ++detailRequest
  detailLoading.value = false
  detailFailed.value = false
  if (!source?.dataSchemaFormat) return
  detailLoading.value = true
  try {
    const detail = await getDataSource(source.dataSourceId)
    if (request === detailRequest) fillForm(detail, detail.dataSchema)
  } catch (error) {
    if (request !== detailRequest) return
    detailFailed.value = true
    const reason = errorMessage(error, '데이터 소스를 찾을 수 없습니다. 목록을 새로고침해 주세요.')
    formError.value = `${reason} 저장한 데이터 모양을 불러오지 못해 지금은 저장할 수 없습니다. 창을 닫고 다시 열어 주세요.`
  } finally {
    if (request === detailRequest) detailLoading.value = false
  }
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

// 틀린 항목은 x-form 검사로 입력칸 아래에 이유를 보여 줍니다(aria-invalid). 표시는 다음 제출 때 다시 정합니다.
const formRef = ref<{ validate: () => boolean } | null>(null)
const FIELD_REQUIRED_MESSAGE = '필수 입력 항목입니다.'
const SHARED_DATA_READ_ONLY_MESSAGE =
  '공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.'
const ATHENA_READ_ONLY_MESSAGE =
  'Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.'
// 읽기만 받는 종류(공용 데이터 DB 테이블, Athena 테이블)의 안내입니다. 다른 종류는 null입니다.
const readOnlyMessage = computed(() => {
  if (isSharedDataTable.value) return SHARED_DATA_READ_ONLY_MESSAGE
  return target.value === 'ATHENA_TABLE' ? ATHENA_READ_ONLY_MESSAGE : null
})
const SCHEMA_RETRY = '원문을 확인하거나 형식을 「기타」로 고르세요.'

function invalidRule(field: FormField) {
  return () => fieldErrors.value[field] ?? true
}

/** 서버(DataSchemas.problem)와 같이 문서 형식만 봅니다. XML은 브라우저 파서가 외부 자원을 읽지 않습니다. */
function dataSchemaProblem(): string | null {
  const text = dataSchema.value.trim()
  const format = dataSchemaFormat.value
  if (!text || !format) return null
  if (new TextEncoder().encode(text).length > DATA_SCHEMA_MAX_BYTES) {
    return '1MB 이하로 입력해 주세요.'
  }
  if (format === 'JSON_SCHEMA' || format === 'AVRO') {
    try {
      JSON.parse(text)
    } catch {
      return `올바른 JSON이 아닙니다. ${SCHEMA_RETRY}`
    }
  }
  if (format === 'XSD') {
    if (/<!DOCTYPE/i.test(text))
      return 'DTD(<!DOCTYPE>)는 넣을 수 없습니다. DOCTYPE 선언을 지워 주세요.'
    const parsed = new DOMParser().parseFromString(text, 'application/xml')
    if (parsed.getElementsByTagName('parsererror').length > 0) {
      return `올바른 XML이 아닙니다. ${SCHEMA_RETRY}`
    }
  }
  return null
}

function validate(): boolean {
  const errors: Partial<Record<FormField, string>> = {}
  if (keyRequired.value && key.value.trim() === '') errors.key = FIELD_REQUIRED_MESSAGE
  if (permissions.value.length === 0) errors.permissions = FIELD_REQUIRED_MESSAGE
  else if (readOnlyMessage.value && permissions.value.some((it) => it !== 'READ')) {
    errors.permissions = readOnlyMessage.value
  }
  if (displayName.value.trim() === '') errors.displayName = FIELD_REQUIRED_MESSAGE
  const schemaProblem = dataSchemaProblem()
  if (schemaProblem) errors.dataSchema = schemaProblem
  fieldErrors.value = errors
  formRef.value?.validate()
  const fields = Object.keys(errors)
  if (fields.length === 1 && errors.permissions && errors.permissions === readOnlyMessage.value) {
    formError.value = readOnlyMessage.value
  } else if (fields.length === 1 && errors.permissions) {
    formError.value = '세부 권한을 하나 이상 골라 주세요.'
  } else if (fields.length > 0 && !schemaProblem) {
    formError.value = '표시 항목을 모두 입력해 주세요.'
  } else if (fields.length > 0) {
    formError.value = '표시한 항목을 고쳐 주세요.'
  }
  return fields.length === 0
}

/** 서버가 알려 준 칸별 오류(400 error.fields)를 입력칸에 보여 줍니다. 보여 줄 칸이 없으면 false입니다. */
function showServerFieldErrors(error: unknown): boolean {
  if (!(error instanceof ApiError) || error.status !== 400) return false
  const errors: Partial<Record<FormField, string>> = {}
  for (const { field, reason } of error.fields) {
    const formField: FormField | null =
      field === 'dataSchemaFormat'
        ? 'dataSchema'
        : ((['key', 'permissions', 'displayName', 'dataSchema'] as const).find(
            (f) => f === field,
          ) ?? null)
    if (formField && !errors[formField]) errors[formField] = reason
  }
  if (Object.keys(errors).length === 0) return false
  fieldErrors.value = errors
  formRef.value?.validate()
  formError.value = '표시한 항목을 고쳐 주세요.'
  return true
}

async function submit() {
  if (submitting.value || detailLoading.value || detailFailed.value) return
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
    dataSchema: dataSchema.value.trim() || null,
    dataSchemaFormat: dataSchemaFormat.value,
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
    // 칸별 오류(400)는 그 입력칸에 보여 줍니다.
    if (showServerFieldErrors(error)) return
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
  { key: 'key', label: '테이블명 · 버킷·경로' },
  { key: 'permissions', label: '세부 권한' },
  { key: 'dataSchemaFormat', label: '데이터 모양', nowrap: true },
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
      <template #cell-dataSchemaFormat="{ row }">
        <StatusBadge v-if="row.dataSchemaFormat" tone="info">
          {{ DATA_SCHEMA_FORMAT_LABELS[row.dataSchemaFormat as DataSchemaFormat] }}
        </StatusBadge>
        <span v-else class="x-fc--tertiary">없음</span>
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
          <x-box contents-gap="small" class="ds-form__stack">
            <!-- 테이블명이 필수에서 선택으로 바뀌면 입력칸을 새로 그려 지난 오류 대신 도움말을 보여 줍니다. -->
            <x-text-field
              :key="keyRequired ? 'key-required' : 'key-optional'"
              v-model="key"
              name="key"
              :maxlength="keyMaxLength"
              :placeholder="keyPlaceholder"
              :rules="invalidRule('key')"
              :helper-text="keyHelperText"
            />
            <div v-if="isObjectStorage" class="ds-guide hp-fs--sm" data-testid="object-key-guide">
              <p>버킷 전체, 폴더, 파일 중 하나를 적습니다. s3://는 붙이지 않습니다.</p>
              <dl class="ds-guide__examples">
                <dt>버킷</dt>
                <dd><code>gscode-report-bucket</code></dd>
                <dt>폴더</dt>
                <dd><code>gscode-report-bucket/news/</code> 끝의 /는 그 아래 전체</dd>
                <dt>파일</dt>
                <dd><code>gscode-report-bucket/news/2026/refining.xml</code></dd>
              </dl>
            </div>
          </x-box>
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

        <x-form-item>
          <template #label>
            데이터 모양
            <span class="ds-form__optional">선택 · AI 에이전트가 읽는 스키마</span>
          </template>
          <x-box contents-gap="small" class="ds-form__stack">
            <div class="ds-guide hp-fs--sm" data-testid="data-schema-guide">
              <p>
                AI 에이전트가 이 데이터를 읽는 코드를 만들 때 컬럼 이름과 타입을 이 원문으로
                정합니다. JSON Schema·XSD·Avro 원문을 그대로 붙여 넣으세요.
              </p>
              <p>
                XML처럼 JSON이 아닌 파일은 XSD를 그대로 넣거나, 읽은 결과의 모양을 JSON Schema로
                적고 <code>contentMediaType</code>(예: <code>application/xml</code>)으로 원본 형식을
                적어도 됩니다.
              </p>
              <p>
                AI 에이전트에는 약 4KB까지 그대로 전달되므로 핵심 컬럼과 설명 위주로 적기를
                권장합니다.
              </p>
            </div>
            <x-text-area
              v-model="dataSchema"
              name="dataSchema"
              class="ds-form__schema"
              :rows="8"
              :disabled="detailLoading || detailFailed"
              :placeholder="
                detailLoading
                  ? '저장한 데이터 모양을 불러오는 중입니다…'
                  : '예: { &quot;$schema&quot;: &quot;https://json-schema.org/draft/2020-12/schema&quot;, ... }'
              "
              :rules="invalidRule('dataSchema')"
            />
            <div v-if="hasDataSchema" class="ds-form__format" data-testid="data-schema-format">
              <span class="ds-form__format-label">
                형식
                <StatusBadge v-if="chosenFormat === null" tone="info">자동 판별</StatusBadge>
              </span>
              <x-radio-field
                :model-value="dataSchemaFormat"
                :items="formatItems"
                aria-label="데이터 모양 형식"
                @update:model-value="selectFormat"
              />
            </div>
          </x-box>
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
        :disabled="submitting || detailLoading || detailFailed"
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
.ds-form__stack {
  width: 100%;
  min-width: 0;
}
.ds-guide {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-accent-blue-tint);
  color: var(--x-color-fg-accent-blue);
}
.ds-guide code {
  font-family: monospace;
  word-break: break-all;
}
.ds-guide__examples {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: var(--x-spacing-2xs) var(--x-spacing-md);
  margin: 0;
}
.ds-guide__examples dt {
  font-weight: 600;
}
.ds-guide__examples dd {
  margin: 0;
}
.ds-form__schema :deep(textarea) {
  font-family: monospace;
  font-size: 12px;
}
.ds-form__format {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-lg);
}
.ds-form__format-label {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-secondary);
  font-size: 13px;
}
.ds-form__optional {
  margin-left: var(--x-spacing-xs);
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  font-weight: 400;
}
</style>
