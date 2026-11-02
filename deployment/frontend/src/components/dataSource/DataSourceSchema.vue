<script setup lang="ts">
import { computed, ref } from 'vue'
import { DATA_SCHEMA_FORMAT_LABELS, getDataSource, type DataSchemaFormat } from '@/api/dataSource'
import { ApiError } from '@/api/http'
import type { XTableColumn } from '@/components/x'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 관리자가 적은 데이터 모양(S15P31A406-426)을 접어 두었다가 펼칠 때 상세(DS-05)로 읽어 보여 줍니다.
// JSON Schema는 컬럼 표로, 나머지 형식이나 표로 바꿀 수 없는 원문은 그대로 코드 블록으로 보여 줍니다.
const props = defineProps<{
  dataSourceId: number
  displayName: string
  format: DataSchemaFormat
}>()

const open = ref(false)
const loading = ref(false)
const error = ref('')
const schema = ref<string | null>(null)
const panelId = computed(() => `data-source-schema-${props.dataSourceId}`)

async function load() {
  loading.value = true
  error.value = ''
  try {
    schema.value = (await getDataSource(props.dataSourceId)).dataSchema ?? ''
  } catch (cause) {
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '데이터 모양을 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loading.value = false
  }
}

function toggle() {
  open.value = !open.value
  if (open.value && schema.value === null && !loading.value) void load()
}

interface SchemaColumn {
  name: string
  type: string
  required: string
  description: string
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function typeOf(property: Record<string, unknown>): string {
  const type = property.type
  const names = Array.isArray(type)
    ? type.map(String).join(' | ')
    : typeof type === 'string'
      ? type
      : ''
  if (names === 'array' && isRecord(property.items)) return `array<${typeOf(property.items)}>`
  const format = typeof property.format === 'string' ? ` (${property.format})` : ''
  return (names || '-') + format
}

/** JSON Schema의 최상위(배열이면 항목) properties를 컬럼 표로 바꿉니다. 바꿀 수 없으면 null입니다. */
const parsed = computed(() => {
  if (props.format !== 'JSON_SCHEMA' || !schema.value) return null
  let root: unknown
  try {
    root = JSON.parse(schema.value)
  } catch {
    return null
  }
  if (!isRecord(root)) return null
  const mediaType = typeof root.contentMediaType === 'string' ? root.contentMediaType : null
  const target = root.type === 'array' && isRecord(root.items) ? root.items : root
  if (!isRecord(target.properties)) return null
  const required = Array.isArray(target.required) ? target.required.map(String) : []
  const columns: SchemaColumn[] = Object.entries(target.properties).map(([name, property]) => ({
    name,
    type: isRecord(property) ? typeOf(property) : '-',
    required: required.includes(name) ? '필수' : '',
    description:
      isRecord(property) && typeof property.description === 'string' ? property.description : '',
  }))
  return { columns, mediaType, isArray: target !== root }
})

const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '컬럼', nowrap: true },
  { key: 'type', label: '타입', nowrap: true },
  { key: 'required', label: '필수', nowrap: true },
  { key: 'description', label: '설명' },
]
</script>

<template>
  <div class="data-source-schema">
    <x-button
      size="small"
      shape="borderless"
      :icon="open ? 'chevron-up' : 'chevron-down'"
      :aria-expanded="open"
      :aria-controls="panelId"
      @click="toggle"
    >
      <span class="sr-only">{{ displayName }}</span>
      {{ open ? '스키마 접기' : '스키마 보기' }}
    </x-button>
    <StatusBadge tone="info">{{ DATA_SCHEMA_FORMAT_LABELS[format] }}</StatusBadge>

    <div
      v-if="open"
      :id="panelId"
      class="data-source-schema__panel"
      data-testid="data-source-schema"
    >
      <p v-if="loading" class="x-fc--secondary hp-fs--sm" role="status">
        데이터 모양을 불러오는 중입니다…
      </p>
      <div v-else-if="error" class="data-source-schema__error">
        <p class="x-fc--secondary hp-fs--sm" role="alert">{{ error }}</p>
        <x-button size="small" text="다시 시도" @click="load" />
      </div>
      <template v-else-if="parsed">
        <p
          v-if="parsed.mediaType || parsed.isArray"
          class="x-fc--secondary hp-fs--sm"
          data-testid="data-source-schema-note"
        >
          <template v-if="parsed.isArray">한 행씩 담긴 목록입니다.</template>
          <template v-if="parsed.mediaType"> 원본 형식: {{ parsed.mediaType }}</template>
        </p>
        <x-table
          :columns="COLUMNS"
          :rows="parsed.columns"
          row-key="name"
          :caption="`${displayName} 컬럼`"
          empty-text="컬럼이 없습니다."
        />
      </template>
      <pre
        v-else
        class="data-source-schema__code hp-fs--sm"
        tabindex="0"
        :aria-label="`${displayName} 데이터 모양 원문`"
        >{{ schema }}</pre>
    </div>
  </div>
</template>

<style scoped>
.data-source-schema {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
}
.data-source-schema__panel {
  display: flex;
  flex-basis: 100%;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.data-source-schema__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.data-source-schema__code {
  max-height: 240px;
  margin: 0;
  padding: var(--x-spacing-md);
  overflow: auto;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
  font-family: monospace;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
