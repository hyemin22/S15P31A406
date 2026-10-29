<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { HistoryIcon, KeyRoundIcon, PlayIcon, TableIcon } from '@lucide/vue'
import {
  WRITE_CONFIRM_REQUIRED,
  getAppDatabase,
  getAppDatabaseTables,
  getAppSqlLogs,
  runAppSql,
  type AppDatabaseStatus,
  type AppDatabaseTables,
  type AppDbEnv,
  type AppSqlAudit,
  type AppSqlResult,
} from '@/api/appDatabase'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { formatDateTime } from '@/lib/format'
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
 * 앱 상세의 「앱 DB」(ADB-01 · 02, SQL-01 · 03, ADR 0035 10절, S15P31A406-348).
 * 테스트 DB · 공개 DB 중 하나를 골라 크기 · 스키마를 보고, 담당 현업자는 SQL 한 문장을 실행합니다.
 * 공개 DB의 쓰기 문장은 서버가 ERR-ADB-03으로 멈추므로 앱 이름을 입력하는 확인 창을 거쳐 다시 보냅니다.
 * 앱 DB를 쓸 수 없는 앱(기능 꺼짐 · 정적 앱)이면 카드를 그리지 않습니다. 실제 권한은 서버가 다시 확인합니다.
 */
const props = defineProps<{
  project: ProjectDetail
  /** 담당 현업자면 true. 관리자는 false로 넘겨 상태 · 스키마 · 기록만 봅니다(실행은 운영 관리 서비스 상세). */
  editable: boolean
}>()

const ENVS: AppDbEnv[] = ['DEV', 'PROD']
const ENV_LABELS: Record<AppDbEnv, string> = { DEV: '테스트 DB', PROD: '공개 DB' }
const ENV_HINTS: Record<AppDbEnv, string> = {
  DEV: '확인용 주소의 앱이 쓰는 DB입니다. 확인용 배포마다 공개 DB를 복제해 새로 만듭니다.',
  PROD: '공개 주소의 앱이 쓰는 실제 데이터입니다. 데이터를 바꾸는 문장은 확인을 한 번 더 받습니다.',
}
const MB = 1024 * 1024

const isStatic = computed(() => props.project.type === 'STATIC_WEBSITE')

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

const current = computed(() => status.value?.databases.find((item) => item.env === env.value))
const readOnlyNow = computed(() => env.value === 'PROD' && !!status.value?.promoting)
const usage = computed(() => {
  const size = current.value?.sizeBytes
  const limit = status.value?.sizeLimitBytes
  if (size == null || !limit) return null
  return { percent: Math.min(100, Math.round((size / limit) * 100)), over: size > limit }
})

function formatMb(bytes: number): string {
  return `${(bytes / MB).toLocaleString(undefined, { maximumFractionDigits: 1 })}MB`
}

function messageOf(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

async function loadStatus() {
  if (isStatic.value) return
  statusError.value = ''
  try {
    status.value = await getAppDatabase(props.project.projectId)
    const firstExisting = status.value.databases.find((item) => item.exists)
    if (firstExisting && !current.value?.exists) env.value = firstExisting.env
  } catch (error) {
    statusError.value = messageOf(error, '앱 DB 상태를 불러오지 못했습니다. 다시 시도해 주세요.')
  }
}

let tablesSeq = 0

async function loadTables() {
  tables.value = null
  tablesError.value = ''
  if (!current.value?.exists) return
  const seq = ++tablesSeq
  try {
    const loaded = await getAppDatabaseTables(props.project.projectId, env.value)
    if (seq === tablesSeq) tables.value = loaded
  } catch (error) {
    if (seq === tablesSeq) tablesError.value = messageOf(error, '스키마를 불러오지 못했습니다.')
  }
}

function insertSelect(table: string) {
  sql.value = `SELECT * FROM "${table.replace(/"/g, '""')}" LIMIT 100`
}

async function execute(confirmWrite = false) {
  const statement = confirmWrite ? pendingSql.value : sql.value
  if (!statement.trim() || running.value) return
  running.value = true
  runError.value = ''
  runErrorDetail.value = ''
  if (!confirmWrite) result.value = null
  try {
    result.value = await runAppSql(props.project.projectId, env.value, statement, confirmWrite)
    confirmOpen.value = false
    // 쓰기 · DDL 뒤에는 크기 · 스키마가 바뀌었을 수 있습니다.
    if (!result.value.hasResultSet) void loadTables()
  } catch (error) {
    if (error instanceof ApiError && error.code === WRITE_CONFIRM_REQUIRED) {
      pendingSql.value = statement
      confirmName.value = ''
      confirmOpen.value = true
    } else {
      confirmOpen.value = false
      runError.value = messageOf(error, 'SQL을 실행하지 못했습니다. 다시 시도해 주세요.')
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

async function openLogs() {
  logsOpen.value = true
  logs.value = null
  logsError.value = ''
  try {
    logs.value = (await getAppSqlLogs(props.project.projectId, env.value)).data
  } catch (error) {
    logsError.value = messageOf(error, '실행 기록을 불러오지 못했습니다.')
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
  void loadTables()
})

watch(
  () => props.project.projectId,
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
  <SectionCard v-if="!isStatic && (statusError || status?.available)" title="앱 DB">
    <template v-if="status" #actions>
      <Button size="sm" variant="outline" :disabled="!current?.exists" @click="openLogs">
        <HistoryIcon aria-hidden="true" />실행 기록
      </Button>
    </template>

    <p v-if="statusError" role="alert" class="text-danger">{{ statusError }}</p>

    <template v-else-if="status">
      <div role="group" aria-label="앱 DB 환경" class="flex gap-2">
        <Button
          v-for="item in ENVS"
          :key="item"
          size="sm"
          :variant="env === item ? 'default' : 'outline'"
          :aria-pressed="env === item"
          @click="env = item"
        >
          {{ ENV_LABELS[item] }}
        </Button>
      </div>
      <p class="text-caption text-muted-foreground">{{ ENV_HINTS[env] }}</p>

      <p v-if="!current?.exists" class="text-muted-foreground" data-testid="app-db-missing">
        아직 이 환경의 앱 DB가 없습니다.
        {{
          env === 'DEV'
            ? '앱 DB를 쓰는 확인용 배포를 하면 만들어집니다.'
            : '앱 전용 DB를 넣어 공개 승인을 받으면 만들어집니다.'
        }}
      </p>

      <template v-else-if="current">
        <dl class="grid grid-cols-[96px_minmax(0,1fr)] gap-y-2">
          <dt class="text-muted-foreground">크기</dt>
          <dd class="flex flex-col gap-1">
            <span v-if="current.sizeBytes != null" data-testid="app-db-size">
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
                class="h-full rounded-full"
                :class="
                  usage.over ? 'bg-destructive' : usage.percent >= 80 ? 'bg-warning' : 'bg-primary'
                "
                :style="{ width: `${usage.percent}%` }"
              />
            </div>
            <span v-if="usage?.over" class="text-caption text-danger">
              한도를 넘어 데이터를 추가 · 수정할 수 없습니다. 지운 뒤 관리자에게 공간 정리를 요청해
              주세요.
            </span>
          </dd>
          <dt class="text-muted-foreground">마이그레이션</dt>
          <dd>{{ current.migrationVersion ? `V${current.migrationVersion}` : '없음' }}</dd>
        </dl>

        <p v-if="readOnlyNow" role="status" class="rounded-lg bg-muted p-3 text-caption">
          공개 승인 전환 중이라 공개 DB는 조회만 할 수 있습니다.
        </p>

        <section aria-label="스키마" class="flex flex-col gap-2">
          <h4 class="font-bold">테이블</h4>
          <p v-if="tablesError" role="alert" class="text-caption text-danger">{{ tablesError }}</p>
          <p v-else-if="!tables" role="status" class="text-caption text-muted-foreground">
            스키마를 불러오는 중입니다.
          </p>
          <p v-else-if="!tables.tables.length" class="text-caption text-muted-foreground">
            아직 테이블이 없습니다. 테이블은 앱의 마이그레이션(Flyway)으로 만듭니다.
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
                  <span class="text-caption text-muted-foreground"
                    >{{ table.columns.length }}열</span
                  >
                  <Button
                    v-if="editable"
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
                    <span v-if="column.comment" class="text-muted-foreground"
                      >· {{ column.comment }}</span
                    >
                  </li>
                </ul>
              </details>
            </li>
          </ul>
          <p v-if="tables?.truncated" class="text-caption text-muted-foreground">
            테이블이 많아 앞의 {{ tables.tables.length }}개만 보여 줍니다.
          </p>
        </section>

        <section v-if="editable" aria-label="SQL 실행" class="flex flex-col gap-2 border-t pt-4">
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
              한 번에 한 문장 · 10초 · 결과 500행까지. 데이터 조회 · 추가 · 수정 · 삭제만 됩니다.
            </p>
            <Button size="sm" :disabled="running || !sql.trim()" @click="execute()">
              <PlayIcon aria-hidden="true" />{{ running ? '실행하고 있습니다' : '실행' }}
            </Button>
          </div>
        </section>
        <p v-else class="border-t pt-4 text-caption text-muted-foreground">
          SQL은 담당 현업자만 실행합니다. 관리자는 운영 관리의 서비스 상세에서 실행합니다.
        </p>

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
          실행한 문장은 모두 기록됩니다. 결과에 개인정보가 있을 수 있으니 화면을 다른 곳에 옮기지
          마세요. AI 도구에는 테이블 구조만 보입니다.
        </p>
      </template>
    </template>

    <AlertDialog v-if="editable" v-model:open="confirmOpen">
      <AlertDialogContent class="text-body">
        <AlertDialogHeader>
          <AlertDialogTitle class="text-card-title font-bold"
            >공개 DB의 데이터를 바꿀까요?</AlertDialogTitle
          >
          <AlertDialogDescription class="text-caption">
            공개 주소의 앱이 쓰는 실제 데이터입니다. 실행하면 되돌릴 수 없습니다. 계속하려면 앱 이름
            <strong class="text-foreground">{{ project.name }}</strong
            >을(를) 입력해 주세요.
          </AlertDialogDescription>
        </AlertDialogHeader>
        <pre
          class="max-h-40 overflow-auto rounded-lg bg-muted p-3 font-mono text-caption whitespace-pre-wrap"
          >{{ pendingSql }}</pre>
        <Input
          v-model="confirmName"
          aria-label="앱 이름 확인"
          :placeholder="project.name"
          autocomplete="off"
        />
        <AlertDialogFooter>
          <AlertDialogCancel>취소</AlertDialogCancel>
          <!-- 실패하면 창을 닫고 카드에 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
          <Button
            data-app-db-confirm
            variant="destructive"
            :disabled="running || confirmName.trim() !== project.name"
            @click="execute(true)"
          >
            {{ running ? '실행하고 있습니다' : '실행' }}
          </Button>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>

    <Dialog v-model:open="logsOpen">
      <DialogContent class="flex max-h-[85dvh] flex-col text-body sm:max-w-3xl">
        <DialogHeader>
          <DialogTitle class="text-card-title font-bold"
            >{{ ENV_LABELS[env] }} 실행 기록</DialogTitle
          >
          <DialogDescription class="text-caption"
            >최근 20건입니다. 기록은 고칠 수 없습니다.</DialogDescription
          >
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
              <span>{{ formatDateTime(audit.executedAt) }}</span>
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
            <Button variant="outline" size="sm">닫기</Button>
          </DialogClose>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </SectionCard>
</template>
