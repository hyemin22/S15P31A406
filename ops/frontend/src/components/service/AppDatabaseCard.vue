<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { EraserIcon, HistoryIcon, KeyRoundIcon, PlayIcon, TableIcon } from '@lucide/vue'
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
import { cn } from '@/lib/utils'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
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
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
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

const ENVS: AppDbEnv[] = ['DEV', 'PROD']
const ENV_LABELS: Record<AppDbEnv, string> = { DEV: '테스트 DB', PROD: '공개 DB' }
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
      <div class="flex flex-wrap gap-2">
        <Button
          size="sm"
          variant="secondary"
          :disabled="!current?.exists || busy || readOnlyNow || vacuumTables.length === 0"
          @click="vacuumOpen = true"
        >
          <EraserIcon aria-hidden="true" />공간 정리
        </Button>
        <Button size="sm" variant="secondary" :disabled="!current?.exists" @click="openLogs">
          <HistoryIcon aria-hidden="true" />실행 기록
        </Button>
      </div>
    </template>

    <p v-if="statusError" role="alert" class="text-danger">
      앱 DB 정보를 불러오지 못했습니다. {{ statusError }}
    </p>

    <template v-else-if="status">
      <div class="flex gap-1.5" role="group" aria-label="앱 DB 환경">
        <Button
          v-for="item in ENVS"
          :key="item"
          variant="secondary"
          size="sm"
          :aria-pressed="env === item"
          :class="env === item && 'ring-2 ring-brand'"
          :disabled="busy"
          @click="env = item"
        >
          {{ ENV_LABELS[item] }}
        </Button>
      </div>
      <p class="text-caption text-muted-foreground">{{ ENV_HINTS[env] }}</p>

      <p v-if="!current?.exists" class="text-muted-foreground" data-testid="app-db-missing">
        이 환경에는 아직 앱 DB가 없습니다.
      </p>

      <template v-else-if="current">
        <dl class="grid grid-cols-[max-content_minmax(0,1fr)] gap-x-6 gap-y-2">
          <dt class="text-muted-foreground">크기</dt>
          <dd class="flex flex-col gap-1">
            <span v-if="current.sizeBytes != null" class="tabular-nums" data-testid="app-db-size">
              {{ formatMb(current.sizeBytes) }} / {{ formatMb(status.sizeLimitBytes) }}
            </span>
            <span v-else class="text-muted-foreground">아직 재지 않았습니다</span>
            <div
              v-if="usage"
              class="h-1.5 w-full max-w-60 overflow-hidden rounded-full bg-muted"
              role="progressbar"
              :aria-valuenow="usage.percent"
              aria-valuemin="0"
              aria-valuemax="100"
              aria-label="한도 대비 크기"
            >
              <div
                :class="
                  cn(
                    'h-full rounded-full',
                    usage.over ? 'bg-danger' : usage.percent >= 80 ? 'bg-warning' : 'bg-brand',
                  )
                "
                :style="{ width: `${usage.percent}%` }"
              />
            </div>
            <span v-if="usage?.over" class="text-caption text-danger">
              한도를 넘어 앱이 데이터를 추가 · 수정할 수 없습니다. 지운 데이터의 공간은 「공간
              정리」로 되찾습니다.
            </span>
          </dd>
          <dt class="text-muted-foreground">마이그레이션</dt>
          <dd>{{ current.migrationVersion ? `V${current.migrationVersion}` : '없음' }}</dd>
        </dl>

        <p v-if="readOnlyNow" role="status" class="rounded-lg bg-muted px-4 py-3 text-caption">
          공개 승인 전환 중이라 공개 DB는 조회만 할 수 있고 공간 정리도 하지 않습니다.
        </p>
        <p
          v-if="vacuuming"
          role="status"
          class="rounded-lg bg-info-soft px-4 py-3 text-info-soft-foreground"
        >
          공간을 정리하고 있습니다. {{ vacuumDone }} / {{ vacuumTotal }}개 테이블
        </p>
        <div
          v-else-if="vacuumSummary"
          role="status"
          data-testid="app-db-vacuum-summary"
          :class="
            cn(
              'flex flex-col gap-1 rounded-lg px-4 py-3',
              vacuumSummary.failed.length
                ? 'bg-warning-soft text-warning-soft-foreground'
                : 'bg-success-soft text-success-soft-foreground',
            )
          "
        >
          <p>
            공간 정리를 마쳤습니다. {{ formatMb(vacuumSummary.freedBytes) }}를 되찾았습니다.
            <template v-if="vacuumSummary.failed.length">
              {{ vacuumSummary.failed.length }}개 테이블은 정리하지 못했습니다.
            </template>
          </p>
          <ul v-if="vacuumSummary.failed.length" class="text-caption">
            <li v-for="item in vacuumSummary.failed" :key="item.table" class="break-all">
              <span class="font-mono">{{ item.table }}</span> · {{ item.reason }}
            </li>
          </ul>
        </div>

        <section aria-label="스키마" class="flex flex-col gap-2">
          <h4 class="font-bold">테이블</h4>
          <p v-if="tablesError" role="alert" class="text-caption text-danger">{{ tablesError }}</p>
          <p v-else-if="!tables" role="status" class="text-caption text-muted-foreground">
            스키마를 불러오는 중입니다.
          </p>
          <p v-else-if="!tables.tables.length" class="text-caption text-muted-foreground">
            아직 테이블이 없습니다.
          </p>
          <ul v-else class="flex max-h-72 flex-col gap-1 overflow-auto rounded-lg border p-2">
            <li v-for="table in tables.tables" :key="table.name" data-testid="app-db-table">
              <details>
                <summary
                  class="flex cursor-pointer items-center gap-2 rounded px-1 py-0.5 hover:bg-muted"
                >
                  <TableIcon class="size-4 text-muted-foreground" aria-hidden="true" />
                  <span class="font-mono break-all">{{ table.name }}</span>
                  <Badge v-if="table.kind === 'VIEW'" variant="outline">뷰</Badge>
                  <span class="text-caption text-muted-foreground">
                    {{ table.columns.length }}열
                  </span>
                  <Button
                    size="xs"
                    variant="ghost"
                    class="ml-auto"
                    :aria-label="`${table.name} 조회 문장 넣기`"
                    @click.prevent="insertSelect(table.name)"
                  >
                    조회
                  </Button>
                </summary>
                <ul class="ml-7 flex flex-col gap-0.5 py-1 text-caption">
                  <li
                    v-for="column in table.columns"
                    :key="column.name"
                    class="flex flex-wrap gap-2"
                  >
                    <KeyRoundIcon
                      v-if="column.primaryKey"
                      class="size-3.5 text-muted-foreground"
                      aria-label="기본 키"
                    />
                    <span class="font-mono">{{ column.name }}</span>
                    <span class="font-mono text-muted-foreground">{{ column.type }}</span>
                    <span v-if="!column.nullable" class="text-muted-foreground">NOT NULL</span>
                    <span v-if="column.comment" class="text-muted-foreground">
                      · {{ column.comment }}
                    </span>
                  </li>
                </ul>
              </details>
            </li>
          </ul>
          <p v-if="tables?.truncated" class="text-caption text-muted-foreground">
            테이블이 많아 앞의 {{ tables.tables.length }}개만 보여 줍니다.
          </p>
        </section>

        <section aria-label="SQL 실행" class="flex flex-col gap-2 border-t pt-4">
          <label for="app-db-sql" class="font-bold">SQL</label>
          <Textarea
            id="app-db-sql"
            v-model="sql"
            class="min-h-28 font-mono"
            spellcheck="false"
            placeholder="SELECT * FROM 테이블 LIMIT 100"
            @keydown="onKeydown"
          />
          <div class="flex flex-wrap items-center justify-between gap-2">
            <p class="text-caption text-muted-foreground">
              관리 계정(모든 권한) · 한 번에 한 문장 · 60초 · 결과 500행까지. 비상 조치에만 씁니다.
            </p>
            <Button size="sm" :disabled="busy || !sql.trim()" @click="execute()">
              <PlayIcon aria-hidden="true" />{{ running ? '실행하고 있습니다' : '실행' }}
            </Button>
          </div>
        </section>

        <div v-if="runError" role="alert" class="flex flex-col gap-1 text-caption">
          <p class="text-danger">{{ runError }}</p>
          <p v-if="runErrorDetail" class="font-mono break-all text-muted-foreground">
            {{ runErrorDetail }}
          </p>
        </div>

        <section v-if="result" aria-label="실행 결과" class="flex flex-col gap-2">
          <p
            role="status"
            class="text-caption text-muted-foreground"
            data-testid="app-db-result-summary"
          >
            <template v-if="result.hasResultSet">{{ result.rowCount.toLocaleString() }}행</template>
            <template v-else>{{ result.rowCount.toLocaleString() }}행을 바꿨습니다</template>
            · {{ result.durationMs.toLocaleString() }}ms
            <template v-if="result.truncated"> · 결과가 많아 일부만 보여 줍니다</template>
          </p>
          <div v-if="result.hasResultSet" class="max-h-96 overflow-auto rounded-lg border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead
                    v-for="(column, index) in result.columns"
                    :key="index"
                    class="font-mono"
                  >
                    {{ column.name }}
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableEmpty
                  v-if="!result.rows.length"
                  :colspan="Math.max(result.columns.length, 1)"
                >
                  결과가 없습니다.
                </TableEmpty>
                <TableRow
                  v-for="(row, rowIndex) in result.rows"
                  :key="rowIndex"
                  data-testid="app-db-result-row"
                >
                  <TableCell
                    v-for="(cell, cellIndex) in row"
                    :key="cellIndex"
                    class="max-w-80 font-mono"
                  >
                    <span v-if="cell === null" class="text-muted-foreground">NULL</span>
                    <span v-else class="line-clamp-3 break-all whitespace-pre-wrap" :title="cell">
                      {{ cell }}
                    </span>
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
        </section>

        <p class="text-caption text-muted-foreground">
          실행한 문장은 모두 기록되고 담당 현업자도 실행 기록에서 봅니다. 결과에 개인정보가 있을 수
          있으니 화면을 다른 곳에 옮기지 마세요.
        </p>
      </template>
    </template>

    <AlertDialog v-model:open="confirmOpen">
      <AlertDialogContent class="sm:max-w-[500px]">
        <AlertDialogHeader>
          <AlertDialogTitle class="text-lg font-bold">공개 DB를 바꿀까요?</AlertDialogTitle>
          <AlertDialogDescription>
            공개 주소의 앱이 쓰는 실제 데이터입니다. 실행하면 되돌릴 수 없습니다. 테이블 구조를
            바꾸는 문장(DDL)은 앱의 마이그레이션 기록과 어긋나 다음 공개 때 마이그레이션이 실패할 수
            있으니 비상 조치에만 쓰세요. 계속하려면 앱 이름
            <strong class="text-foreground">{{ appName }}</strong
            >을(를) 입력해 주세요.
          </AlertDialogDescription>
        </AlertDialogHeader>
        <pre
          class="max-h-40 overflow-auto rounded-lg bg-muted p-3 font-mono text-caption whitespace-pre-wrap"
          >{{ pendingSql }}</pre>
        <Input
          v-model="confirmName"
          aria-label="앱 이름 확인"
          :placeholder="appName"
          autocomplete="off"
        />
        <AlertDialogFooter>
          <AlertDialogCancel variant="secondary" :disabled="running">취소</AlertDialogCancel>
          <!-- 실패하면 창을 닫고 카드에 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
          <Button
            data-app-db-confirm
            variant="destructive"
            :disabled="running || confirmName.trim() !== appName"
            @click="execute(true)"
          >
            {{ running ? '실행하고 있습니다' : '실행' }}
          </Button>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>

    <AlertDialog v-model:open="vacuumOpen">
      <AlertDialogContent class="sm:max-w-[500px]">
        <AlertDialogHeader>
          <AlertDialogTitle class="text-lg font-bold">
            {{ ENV_LABELS[env] }} 공간을 정리할까요?
          </AlertDialogTitle>
          <AlertDialogDescription>
            테이블 {{ vacuumTables.length }}개를 하나씩 다시 써서(VACUUM FULL) 지운 데이터가
            차지하던 파일 공간을 되찾습니다. 테이블마다 정리하는 동안(보통 수십 초 안팎) 앱이 그
            테이블을 읽고 쓰지 못합니다. 다른 작업이 잡고 있는 테이블은 건너뜁니다.
          </AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel variant="secondary">취소</AlertDialogCancel>
          <Button data-app-db-vacuum-confirm @click="vacuumAll">정리</Button>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>

    <Dialog v-model:open="logsOpen">
      <DialogContent class="flex max-h-[85dvh] flex-col sm:max-w-3xl">
        <DialogHeader>
          <DialogTitle class="text-lg font-bold">{{ ENV_LABELS[env] }} 실행 기록</DialogTitle>
          <DialogDescription>
            담당자 · 관리자 콘솔의 최근 20건입니다. 기록은 고칠 수 없습니다.
          </DialogDescription>
        </DialogHeader>
        <p v-if="logsError" role="alert" class="text-caption text-danger">{{ logsError }}</p>
        <p v-else-if="!logs" role="status" class="text-caption text-muted-foreground">
          불러오는 중입니다.
        </p>
        <p v-else-if="!logs.length" class="text-caption text-muted-foreground">
          실행 기록이 없습니다.
        </p>
        <ol v-else class="flex min-h-0 flex-col gap-2 overflow-auto" aria-label="실행 기록 목록">
          <li
            v-for="audit in logs"
            :key="audit.auditId"
            data-testid="app-db-audit"
            class="flex flex-col gap-1 rounded-lg border p-3"
          >
            <div class="flex flex-wrap items-center gap-2 text-caption text-muted-foreground">
              <span class="tabular-nums">{{ formatTime(audit.executedAt) }}</span>
              <span>{{ audit.memberName }}</span>
              <Badge v-if="audit.account === 'ADMIN'" variant="secondary">관리자</Badge>
              <Badge v-if="audit.write" variant="outline">쓰기</Badge>
              <span>{{ resultLabel(audit) }}</span>
            </div>
            <pre class="max-h-32 overflow-auto font-mono text-caption whitespace-pre-wrap">{{
              audit.statement
            }}</pre>
          </li>
        </ol>
        <DialogFooter>
          <DialogClose as-child>
            <Button variant="secondary" size="sm">닫기</Button>
          </DialogClose>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </SectionCard>
</template>
