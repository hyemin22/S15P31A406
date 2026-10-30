<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  WRITE_CONFIRM_REQUIRED,
  getAppDatabase,
  getAppDatabaseTables,
  getAppSqlLogs,
  runAdminSql,
  vacuumAppTable,
  type AppDatabaseStatus,
  type AppDatabaseTables,
  type AppDbEnv,
  type AppSqlAudit,
  type AppSqlResult,
} from '@/api/appDatabase'
import { ApiError, errorMessage } from '@/api/client'
import { formatDate, formatHourMinute } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import SectionCard from '@/components/common/SectionCard.vue'

/**
 * 서비스 상세의 「앱 DB」(관리자 SQL 콘솔 SQL-02, 공간 정리 ADB-03, ADR 0035 10 · 13절, S15P31A406-349).
 * 테스트 DB · 공개 DB 중 하나를 골라 크기 · 스키마를 보고, 관리 계정(모든 권한)으로 SQL 한 문장을 실행합니다.
 * 공개 DB의 쓰기 문장(DDL 포함)은 서버가 ERR-ADB-03으로 멈추므로 앱 이름을 입력하는 확인 창을 거쳐 다시 보냅니다.
 * 「공간 정리」는 테이블마다 VACUUM FULL을 차례로 요청합니다. 앱 DB를 쓸 수 없는 앱이면 카드를 그리지 않습니다.
 */
const props = defineProps<{
  projectId: number
  /** 공개 DB 쓰기 확인 창에서 입력받는 앱 이름 */
  appName: string
}>()

const ENV_LABELS: Record<AppDbEnv, string> = { DEV: '테스트 DB', PROD: '공개 DB' }
const ENV_ITEMS = (['DEV', 'PROD'] as const).map((value) => ({ value, text: ENV_LABELS[value] }))
const ENV_HINTS: Record<AppDbEnv, string> = {
  DEV: '확인용 주소의 앱이 쓰는 DB입니다. 확인용 배포마다 공개 DB를 복제해 새로 만듭니다.',
  PROD: '공개 주소의 앱이 쓰는 실제 데이터입니다. 데이터나 구조를 바꾸는 문장은 확인을 한 번 더 받습니다.',
}
const MB = 1024 * 1024

const status = ref<AppDatabaseStatus | null>(null)
const statusError = ref('')
const env = ref<AppDbEnv>('DEV')
const tables = ref<AppDatabaseTables | null>(null)
const tablesError = ref('')

const sql = ref('')
const running = ref(false)
const result = ref<AppSqlResult | null>(null)
const runError = ref('')
const runErrorDetail = ref('')

const confirmOpen = ref(false)
const confirmName = ref('')
const pendingSql = ref('')

const logsOpen = ref(false)
const logs = ref<AppSqlAudit[] | null>(null)
const logsError = ref('')

const vacuumOpen = ref(false)
const vacuuming = ref(false)
const vacuumDone = ref(0)
const vacuumTotal = ref(0)
const vacuumSummary = ref<{
  freedBytes: number
  failed: { table: string; reason: string }[]
} | null>(null)

const current = computed(() => status.value?.databases.find((item) => item.env === env.value))
const readOnlyNow = computed(() => env.value === 'PROD' && !!status.value?.promoting)
const busy = computed(() => running.value || vacuuming.value)
/** 정리할 수 있는 것은 테이블뿐입니다(뷰 제외). */
const vacuumTables = computed(() =>
  (tables.value?.tables ?? []).filter((table) => table.kind === 'TABLE').map((table) => table.name),
)
const usage = computed(() => {
  const size = current.value?.sizeBytes
  const limit = status.value?.sizeLimitBytes
  if (size == null || !limit) return null
  return { percent: Math.min(100, Math.round((size / limit) * 100)), over: size > limit }
})

/** 결과 열 이름은 겹칠 수 있어(SELECT 1, 1) 순서로 칸 키를 만듭니다. */
const resultColumns = computed<XTableColumn[]>(() =>
  (result.value?.columns ?? []).map((column, index) => ({ key: `c${index}`, label: column.name })),
)
const resultRows = computed(() =>
  (result.value?.rows ?? []).map((row) =>
    Object.fromEntries(row.map((cell, index) => [`c${index}`, cell])),
  ),
)
/** 결과 행은 키가 없어 순서로 구분합니다. */
const resultRowKey = (_row: unknown, index: number) => index

function formatMb(bytes: number): string {
  return `${(bytes / MB).toLocaleString('ko-KR', { maximumFractionDigits: 1 })}MB`
}

function formatTime(iso: string): string {
  return `${formatDate(iso)} ${formatHourMinute(iso)}`
}

async function loadStatus() {
  statusError.value = ''
  try {
    status.value = await getAppDatabase(props.projectId)
    const firstExisting = status.value.databases.find((item) => item.exists)
    if (firstExisting && !current.value?.exists) env.value = firstExisting.env
  } catch (error) {
    statusError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
  }
}

let tablesSeq = 0

async function loadTables() {
  tables.value = null
  tablesError.value = ''
  if (!status.value?.available || !current.value?.exists) return
  const seq = ++tablesSeq
  try {
    const loaded = await getAppDatabaseTables(props.projectId, env.value)
    if (seq === tablesSeq) tables.value = loaded
  } catch (error) {
    if (seq === tablesSeq) tablesError.value = errorMessage(error)
  }
}

function insertSelect(table: string) {
  sql.value = `SELECT * FROM "${table.replace(/"/g, '""')}" LIMIT 100`
}

async function execute(confirmWrite = false) {
  const statement = confirmWrite ? pendingSql.value : sql.value
  if (!statement.trim() || busy.value) return
  running.value = true
  runError.value = ''
  runErrorDetail.value = ''
  if (!confirmWrite) result.value = null
  try {
    result.value = await runAdminSql(props.projectId, env.value, statement, confirmWrite)
    confirmOpen.value = false
    // 쓰기 · DDL 뒤에는 스키마가 바뀌었을 수 있습니다.
    if (!result.value.hasResultSet) void loadTables()
  } catch (error) {
    if (error instanceof ApiError && error.code === WRITE_CONFIRM_REQUIRED) {
      pendingSql.value = statement
      confirmName.value = ''
      confirmOpen.value = true
    } else {
      confirmOpen.value = false
      runError.value = errorMessage(error)
      runErrorDetail.value = error instanceof ApiError ? (error.fields[0]?.reason ?? '') : ''
    }
  } finally {
    running.value = false
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
    event.preventDefault()
    void execute()
  }
}

/** 테이블마다 차례로 VACUUM FULL을 요청합니다. 한 테이블이 실패해도(잠금 대기 등) 나머지를 계속하고 끝에 알립니다. */
async function vacuumAll() {
  if (busy.value) return
  const targets = vacuumTables.value
  vacuumOpen.value = false
  vacuuming.value = true
  vacuumDone.value = 0
  vacuumTotal.value = targets.length
  vacuumSummary.value = null
  let freedBytes = 0
  const failed: { table: string; reason: string }[] = []
  for (const table of targets) {
    try {
      const done = await vacuumAppTable(props.projectId, env.value, table)
      freedBytes += Math.max(0, done.beforeBytes - done.afterBytes)
    } catch (error) {
      const detail = error instanceof ApiError ? error.fields[0]?.reason : undefined
      failed.push({ table, reason: detail ?? errorMessage(error) })
    }
    vacuumDone.value += 1
  }
  vacuumSummary.value = { freedBytes, failed }
  vacuuming.value = false
  await loadStatus()
}

async function openLogs() {
  logsOpen.value = true
  logs.value = null
  logsError.value = ''
  try {
    logs.value = await getAppSqlLogs(props.projectId, env.value)
  } catch (error) {
    logsError.value = errorMessage(error)
  }
}

function resultLabel(audit: AppSqlAudit): string {
  if (audit.sqlState === null) return '실행 전 거절'
  if (audit.sqlState === '00000') return `성공 · ${audit.rowCount ?? 0}행`
  if (audit.sqlState === '25006') return '확인 요청'
  return `실패 ${audit.sqlState}`
}

watch(env, () => {
  result.value = null
  runError.value = ''
  runErrorDetail.value = ''
  vacuumSummary.value = null
  void loadTables()
})

watch(
  () => props.projectId,
  async () => {
    status.value = null
    await loadStatus()
    await loadTables()
  },
)

onMounted(async () => {
  await loadStatus()
  await loadTables()
})
</script>

<template>
  <SectionCard v-if="statusError || status?.available" title="앱 DB">
    <template v-if="status" #actions>
      <x-button
        size="small"
        icon="eraser"
        text="공간 정리"
        :disabled="!current?.exists || busy || readOnlyNow || vacuumTables.length === 0"
        @click="vacuumOpen = true"
      />
      <x-button
        size="small"
        icon="clock-rewind"
        text="실행 기록"
        :disabled="!current?.exists"
        @click="openLogs"
      />
    </template>

    <p v-if="statusError" role="alert" class="x-fc--error">
      앱 DB 정보를 불러오지 못했습니다. {{ statusError }}
    </p>

    <div v-else-if="status" class="app-db">
      <div class="app-db__env">
        <x-segment-button
          :model-value="env"
          :items="ENV_ITEMS"
          label="앱 DB 환경"
          :disabled="busy"
          @update:model-value="env = $event as AppDbEnv"
        />
        <p class="x-fc--secondary hp-fs--sm">{{ ENV_HINTS[env] }}</p>
      </div>

      <p v-if="!current?.exists" class="x-fc--secondary" data-testid="app-db-missing">
        이 환경에는 아직 앱 DB가 없습니다.
      </p>

      <template v-else-if="current">
        <dl class="app-db__info">
          <dt>크기</dt>
          <dd class="app-db__size">
            <span v-if="current.sizeBytes != null" class="hp-num" data-testid="app-db-size">
              {{ formatMb(current.sizeBytes) }} / {{ formatMb(status.sizeLimitBytes) }}
            </span>
            <span v-else class="x-fc--secondary">아직 재지 않았습니다</span>
            <div
              v-if="usage"
              class="app-db__meter"
              role="progressbar"
              :aria-valuenow="usage.percent"
              aria-valuemin="0"
              aria-valuemax="100"
              aria-label="한도 대비 크기"
            >
              <div
                class="app-db__meter-bar"
                :class="{
                  'app-db__meter-bar--over': usage.over,
                  'app-db__meter-bar--warning': !usage.over && usage.percent >= 80,
                }"
                :style="{ width: `${usage.percent}%` }"
              />
            </div>
            <span v-if="usage?.over" class="x-fc--error hp-fs--sm">
              한도를 넘어 앱이 데이터를 추가 · 수정할 수 없습니다. 지운 데이터의 공간은 「공간
              정리」로 되찾습니다.
            </span>
          </dd>
          <dt>마이그레이션</dt>
          <dd>{{ current.migrationVersion ? `V${current.migrationVersion}` : '없음' }}</dd>
        </dl>

        <p v-if="readOnlyNow" role="status" class="app-db__notice hp-fs--sm">
          공개 승인 전환 중이라 공개 DB는 조회만 할 수 있고 공간 정리도 하지 않습니다.
        </p>
        <p v-if="vacuuming" role="status" class="app-db__notice app-db__notice--info">
          공간을 정리하고 있습니다. {{ vacuumDone }} / {{ vacuumTotal }}개 테이블
        </p>
        <div
          v-else-if="vacuumSummary"
          role="status"
          data-testid="app-db-vacuum-summary"
          class="app-db__notice app-db__summary"
          :class="
            vacuumSummary.failed.length ? 'app-db__notice--warning' : 'app-db__notice--success'
          "
        >
          <p>
            공간 정리를 마쳤습니다. {{ formatMb(vacuumSummary.freedBytes) }}를 되찾았습니다.
            <template v-if="vacuumSummary.failed.length">
              {{ vacuumSummary.failed.length }}개 테이블은 정리하지 못했습니다.
            </template>
          </p>
          <ul v-if="vacuumSummary.failed.length" class="hp-fs--sm">
            <li v-for="item in vacuumSummary.failed" :key="item.table" class="hp-break">
              {{ item.table }} · {{ item.reason }}
            </li>
          </ul>
        </div>

        <section aria-label="스키마" class="app-db__group">
          <h4 class="hp-fw--bold">테이블</h4>
          <p v-if="tablesError" role="alert" class="x-fc--error hp-fs--sm">{{ tablesError }}</p>
          <p v-else-if="!tables" role="status" class="x-fc--secondary hp-fs--sm">
            스키마를 불러오는 중입니다.
          </p>
          <p v-else-if="!tables.tables.length" class="x-fc--secondary hp-fs--sm">
            아직 테이블이 없습니다.
          </p>
          <ul v-else class="app-db__tables">
            <li v-for="table in tables.tables" :key="table.name" data-testid="app-db-table">
              <details>
                <summary class="app-db__table">
                  <x-icon icon="table" size="sm" class="x-fc--secondary" />
                  <span class="hp-break">{{ table.name }}</span>
                  <x-badge v-if="table.kind === 'VIEW'" color="neutral" size="small">뷰</x-badge>
                  <span class="x-fc--secondary hp-fs--sm">{{ table.columns.length }}열</span>
                  <x-button
                    class="app-db__table-action"
                    shape="borderless"
                    size="small"
                    text="조회"
                    :aria-label="`${table.name} 조회 문장 넣기`"
                    @click.prevent="insertSelect(table.name)"
                  />
                </summary>
                <ul class="app-db__columns hp-fs--sm">
                  <li v-for="column in table.columns" :key="column.name" class="app-db__column">
                    <x-icon
                      v-if="column.primaryKey"
                      icon="key-01"
                      size="xs"
                      class="x-fc--secondary"
                      label="기본 키"
                    />
                    <span>{{ column.name }}</span>
                    <span class="x-fc--secondary">{{ column.type }}</span>
                    <span v-if="!column.nullable" class="x-fc--secondary">NOT NULL</span>
                    <span v-if="column.comment" class="x-fc--secondary">
                      · {{ column.comment }}
                    </span>
                  </li>
                </ul>
              </details>
            </li>
          </ul>
          <p v-if="tables?.truncated" class="x-fc--secondary hp-fs--sm">
            테이블이 많아 앞의 {{ tables.tables.length }}개만 보여 줍니다.
          </p>
        </section>

        <x-divider />

        <section aria-label="SQL 실행" class="app-db__group">
          <x-input-label for="app-db-sql">SQL</x-input-label>
          <x-text-area
            id="app-db-sql"
            v-model="sql"
            :rows="5"
            spellcheck="false"
            placeholder="SELECT * FROM 테이블 LIMIT 100"
            @keydown="onKeydown"
          />
          <div class="app-db__run">
            <p class="x-fc--secondary hp-fs--sm">
              관리 계정(모든 권한) · 한 번에 한 문장 · 60초 · 결과 500행까지. 비상 조치에만 씁니다.
            </p>
            <x-button
              shape="solid"
              color="primary"
              size="small"
              icon="play"
              :text="running ? '실행하고 있습니다' : '실행'"
              :disabled="busy || !sql.trim()"
              @click="execute()"
            />
          </div>
        </section>

        <div v-if="runError" role="alert" class="app-db__error hp-fs--sm">
          <p class="x-fc--error">{{ runError }}</p>
          <p v-if="runErrorDetail" class="x-fc--secondary hp-break">{{ runErrorDetail }}</p>
        </div>

        <section v-if="result" aria-label="실행 결과" class="app-db__group">
          <p role="status" class="x-fc--secondary hp-fs--sm" data-testid="app-db-result-summary">
            <template v-if="result.hasResultSet">{{ result.rowCount.toLocaleString() }}행</template>
            <template v-else>{{ result.rowCount.toLocaleString() }}행을 바꿨습니다</template>
            · {{ result.durationMs.toLocaleString() }}ms
            <template v-if="result.truncated"> · 결과가 많아 일부만 보여 줍니다</template>
          </p>
          <x-table
            v-if="result.hasResultSet"
            data-testid="app-db-result"
            :columns="resultColumns"
            :rows="resultRows"
            :row-key="resultRowKey"
            caption="실행 결과"
            empty-text="결과가 없습니다."
            sticky-header
            max-height="384px"
          >
            <template
              v-for="column in resultColumns"
              :key="column.key"
              #[`cell-${column.key}`]="{ value }"
            >
              <span v-if="value === null" class="x-fc--secondary">NULL</span>
              <span v-else class="app-db__cell hp-break hp-pre" :title="String(value)">{{
                value
              }}</span>
            </template>
          </x-table>
        </section>

        <p class="x-fc--secondary hp-fs--sm">
          실행한 문장은 모두 기록되고 담당 현업자도 실행 기록에서 봅니다. 결과에 개인정보가 있을 수
          있으니 화면을 다른 곳에 옮기지 마세요.
        </p>
      </template>
    </div>

    <x-modal v-model:open="confirmOpen" alert size="small" title="공개 DB를 바꿀까요?">
      <p class="x-fc--secondary">
        공개 주소의 앱이 쓰는 실제 데이터입니다. 실행하면 되돌릴 수 없습니다. 테이블 구조를 바꾸는
        문장(DDL)은 앱의 마이그레이션 기록과 어긋나 다음 공개 때 마이그레이션이 실패할 수 있으니
        비상 조치에만 쓰세요. 계속하려면 앱 이름
        <strong class="x-fc--base">{{ appName }}</strong
        >을(를) 입력해 주세요.
      </p>
      <pre class="app-db__statement hp-fs--sm">{{ pendingSql }}</pre>
      <x-text-field
        v-model="confirmName"
        aria-label="앱 이름 확인"
        :placeholder="appName"
        autocomplete="off"
      />
      <template #action>
        <x-button text="취소" :disabled="running" @click="confirmOpen = false" />
        <!-- 실패하면 창을 닫고 카드에 이유를 보여 주려고 확인 함수 대신 창 안의 버튼을 씁니다. -->
        <x-button
          data-app-db-confirm
          shape="solid"
          color="error"
          :disabled="running || confirmName.trim() !== appName"
          :text="running ? '실행하고 있습니다' : '실행'"
          @click="execute(true)"
        />
      </template>
    </x-modal>

    <x-modal
      v-model:open="vacuumOpen"
      alert
      size="small"
      :title="`${ENV_LABELS[env]} 공간을 정리할까요?`"
    >
      <p class="x-fc--secondary">
        테이블 {{ vacuumTables.length }}개를 하나씩 다시 써서(VACUUM FULL) 지운 데이터가 차지하던
        파일 공간을 되찾습니다. 테이블마다 정리하는 동안(보통 수십 초 안팎) 앱이 그 테이블을 읽고
        쓰지 못합니다. 다른 작업이 잡고 있는 테이블은 건너뜁니다.
      </p>
      <template #action>
        <x-button text="취소" @click="vacuumOpen = false" />
        <x-button
          data-app-db-vacuum-confirm
          shape="solid"
          color="primary"
          text="정리"
          @click="vacuumAll"
        />
      </template>
    </x-modal>

    <x-modal v-model:open="logsOpen" size="large" :title="`${ENV_LABELS[env]} 실행 기록`">
      <p class="x-fc--tertiary hp-fs--sm">
        담당자 · 관리자 콘솔의 최근 20건입니다. 기록은 고칠 수 없습니다.
      </p>
      <p v-if="logsError" role="alert" class="x-fc--error hp-fs--sm">{{ logsError }}</p>
      <p v-else-if="!logs" role="status" class="x-fc--secondary hp-fs--sm">불러오는 중입니다.</p>
      <p v-else-if="!logs.length" class="x-fc--secondary hp-fs--sm">실행 기록이 없습니다.</p>
      <ol v-else class="app-db__audits" aria-label="실행 기록 목록">
        <li
          v-for="audit in logs"
          :key="audit.auditId"
          data-testid="app-db-audit"
          class="app-db__audit"
        >
          <div class="app-db__audit-meta x-fc--secondary hp-fs--sm">
            <span class="hp-num">{{ formatTime(audit.executedAt) }}</span>
            <span>{{ audit.memberName }}</span>
            <x-badge v-if="audit.account === 'ADMIN'" color="info" size="small">관리자</x-badge>
            <x-badge v-if="audit.write" color="warning" size="small">쓰기</x-badge>
            <span>{{ resultLabel(audit) }}</span>
          </div>
          <pre class="app-db__statement hp-fs--sm">{{ audit.statement }}</pre>
        </li>
      </ol>
      <template #action>
        <x-button size="small" text="닫기" @click="logsOpen = false" />
      </template>
    </x-modal>
  </SectionCard>
</template>

<style scoped>
.app-db,
.app-db__env,
.app-db__group,
.app-db__error,
.app-db__summary {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.app-db {
  gap: var(--x-spacing-md);
}
.app-db__env {
  align-items: flex-start;
}
.app-db__info {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: var(--x-spacing-sm) var(--x-spacing-xl);
}
.app-db__info dt {
  color: var(--x-color-fg-secondary);
}
.app-db__size {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.app-db__meter {
  width: 100%;
  max-width: 240px;
  height: var(--x-size-base-4xs);
  overflow: hidden;
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-tertiary);
}
.app-db__meter-bar {
  height: 100%;
  border-radius: var(--x-radius-full);
  background: var(--x-color-bg-primary);
}
.app-db__meter-bar--warning {
  background: var(--x-color-bg-warning);
}
.app-db__meter-bar--over {
  background: var(--x-color-fg-error);
}
.app-db__notice {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.app-db__notice--info {
  background: var(--x-color-bg-accent-blue-tint);
  color: var(--x-color-fg-accent-blue);
}
.app-db__notice--warning {
  background: var(--x-color-bg-warning-tint);
  color: var(--x-color-fg-highlight);
}
.app-db__notice--success {
  background: var(--x-color-bg-success-tint);
  color: var(--x-color-fg-success);
}
.app-db__tables {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  max-height: 288px;
  padding: var(--x-spacing-sm);
  overflow: auto;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.app-db__table {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-2xs) var(--x-spacing-xs);
  border-radius: var(--x-radius-sm);
  cursor: pointer;
}
.app-db__table:hover {
  background: var(--x-color-bg-hover);
}
.app-db__table-action {
  margin-left: auto;
}
.app-db__columns {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  padding: var(--x-spacing-xs) 0 var(--x-spacing-xs) var(--x-spacing-2xl);
}
.app-db__column {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.app-db__run {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.app-db__cell {
  display: -webkit-box;
  max-width: 320px;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  line-clamp: 3;
}
.app-db__statement {
  max-height: 160px;
  margin: 0;
  padding: var(--x-spacing-md);
  overflow: auto;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.app-db__audits {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
.app-db__audit {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.app-db__audit-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
</style>
