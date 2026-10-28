<script setup lang="ts">
import { useDocumentVisibility, useIntervalFn } from '@vueuse/core'
import { computed, ref, watch } from 'vue'
import type { AppType, Env, LifecycleEventType, Operation } from '@/api/lifecycle'
import type {
  AppAction,
  AppStatus,
  EnvironmentDetail,
  EnvironmentHealth,
  Health,
  LifecycleBox,
  MetricsPoint,
  MetricsRange,
  ServiceDetail,
  ServiceErrors,
  ServiceMetrics,
  ServiceUsage,
  Stage,
  UsageRange,
} from '@/api/service'
import {
  changeOwner,
  getServiceDetail,
  getServiceErrors,
  getServiceHealth,
  getServiceMetrics,
  getServiceUsage,
} from '@/api/service'
import { searchMembers, type MemberSearchItem } from '@/api/member'
import { ApiError, errorMessage } from '@/api/client'
import {
  archiveService,
  extendService,
  restartService,
  restoreService,
  stopService,
} from '@/api/lifecycle'
import { useLifecycleEvents } from '@/composables/useLifecycleEvents'
import {
  formatDate,
  formatHourMinute,
  formatMonthDay,
  formatMonthDayTime,
  formatNumber,
} from '@/lib/format'
import { cn } from '@/lib/utils'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { Textarea } from '@/components/ui/textarea'
import LifecycleTimeline from '@/components/common/LifecycleTimeline.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import { Skeleton } from '@/components/ui/skeleton'
import StatusBadge, { type StatusTone } from '@/components/common/StatusBadge.vue'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

const TYPE_LABEL: Record<AppType, string> = {
  STATIC_WEBSITE: '정적 웹',
  FE_ONLY: '프론트엔드',
  FE_BE: '프론트엔드 + 백엔드',
  FE_BE_DB: '프론트엔드 + 백엔드 + DB',
}

const STATUS_INFO: Record<AppStatus, { label: string; tone: StatusTone }> = {
  DEVELOPING: { label: '개발 중', tone: 'info' },
  OPERATING: { label: '운영 중', tone: 'success' },
  STOPPED: { label: '중지', tone: 'neutral' },
  ARCHIVED: { label: '보관', tone: 'neutral' },
  DISPOSED: { label: '폐기', tone: 'neutral' },
}

const HEALTH_INFO: Record<Health, { label: string; tone: StatusTone }> = {
  HEALTHY: { label: '정상', tone: 'success' },
  UNHEALTHY: { label: '장애', tone: 'danger' },
  STARTING: { label: '기동 중', tone: 'info' },
  UNKNOWN: { label: '확인 불가', tone: 'warning' },
  NOT_APPLICABLE: { label: '해당 없음', tone: 'neutral' },
}

const OPERATION_LABEL: Record<Operation, string> = {
  STOP: '중지',
  RESTART: '재시작',
  ARCHIVE: '보관',
  RESTORE: '복구',
  DISPOSE: '폐기',
}

// 정리 박스(기능 명세서 9.1.3). 가동 중(ACTIVE)이면 박스를 그리지 않습니다.
const STAGE_INFO: Record<
  Exclude<Stage, 'ACTIVE'>,
  { label: string; tone: StatusTone; enteredOn: string; nextStageOn: string }
> = {
  INACTIVE: { label: '비활성', tone: 'warning', enteredOn: '감지일', nextStageOn: '응답 기한' },
  STOPPED: { label: '중지', tone: 'neutral', enteredOn: '중지일', nextStageOn: '보관 예정일' },
  ARCHIVED: { label: '보관', tone: 'neutral', enteredOn: '보관일', nextStageOn: '폐기 예정일' },
  DISPOSED: { label: '폐기', tone: 'neutral', enteredOn: '폐기일', nextStageOn: '백업 삭제일' },
}

const service = ref<ServiceDetail | null>(null)
const loadError = ref<string | null>(null)
const healthByEnv = ref<Partial<Record<Env, EnvironmentHealth>>>({})
const healthError = ref<string | null>(null)

// 헬스체크·성능 지표·5xx 건수는 백엔드가 있는 앱만 합니다(기능 명세서 9.1.4, 9.1.6, 9.1.7).
const hasBackend = computed(
  () => service.value?.type === 'FE_BE' || service.value?.type === 'FE_BE_DB',
)

// 앱을 바꾸는 사이 늦게 온 이전 앱의 응답이 화면을 덮지 않게 마지막 요청만 반영합니다.
let loadSeq = 0

/** 상세(OPS-10)와 헬스(OPS-02)를 함께 불러옵니다. 헬스가 실패해도 상세는 보여 줍니다. */
async function load() {
  const seq = ++loadSeq
  const [detail, health] = await Promise.allSettled([
    getServiceDetail(props.projectId),
    getServiceHealth(props.projectId),
  ])
  if (seq !== loadSeq) return
  if (detail.status === 'fulfilled') {
    service.value = detail.value
    loadError.value = null
  } else {
    service.value = null
    loadError.value = errorMessage(detail.reason, '서비스를 찾을 수 없습니다.')
  }
  if (health.status === 'fulfilled') {
    healthByEnv.value = Object.fromEntries(health.value.environments.map((env) => [env.env, env]))
    healthError.value = null
  } else {
    healthByEnv.value = {}
    healthError.value = errorMessage(health.reason, '서비스를 찾을 수 없습니다.')
  }
}

function timeText(value: string | null): string {
  return value ? formatMonthDayTime(value) : '—'
}

function healthText(env: EnvironmentDetail): string {
  const label = HEALTH_INFO[env.health].label
  const health = healthByEnv.value[env.env]
  if (env.health === 'UNHEALTHY' && health && health.consecutiveFailures > 0) {
    return `${label} · 연속 실패 ${health.consecutiveFailures}회`
  }
  if (env.health === 'STARTING' && health?.startingUntil) {
    return `${label} · ${formatHourMinute(health.startingUntil)}까지 유예`
  }
  return label
}

const infoItems = computed(() => {
  const detail = service.value
  if (!detail) return []
  return [
    { label: '도메인', value: detail.domain, mono: true },
    { label: 'GitLab 저장소', value: detail.repoUrl ?? '—', mono: true },
    { label: '템플릿', value: detail.template.name, mono: false },
    {
      label: '마지막 접속',
      value: detail.lastAccessedAt ? formatMonthDayTime(detail.lastAccessedAt) : '접속 없음',
      mono: false,
    },
    {
      label: '사용 기한',
      value: detail.expiresAt ? formatDate(detail.expiresAt) : '—',
      mono: false,
    },
    { label: '생성일', value: detail.createdAt ? formatDate(detail.createdAt) : '—', mono: false },
  ]
})

function daysText(daysLeft: number | null): string {
  if (daysLeft === null) return ''
  return daysLeft >= 0 ? ` (D-${daysLeft})` : ` (${-daysLeft}일 지남)`
}

function backupText(box: LifecycleBox): string {
  if (box.backupTarget === 'NONE') return '백업 없음'
  return box.latestBackup ? formatMonthDayTime(box.latestBackup.createdAt) : '—'
}

const lifecycleRows = computed(() => {
  const box = service.value?.lifecycle
  if (!box || box.stage === 'ACTIVE') return []
  const info = STAGE_INFO[box.stage]
  const rows = [
    { label: info.enteredOn, value: box.enteredOn ? formatMonthDay(box.enteredOn) : '—' },
  ]
  if (box.stage === 'INACTIVE') {
    rows.push({
      label: '현업자 알림',
      value: box.notifiedOn ? formatMonthDay(box.notifiedOn) : '알림 대기',
    })
  }
  rows.push({
    label: info.nextStageOn,
    value: box.nextStageOn ? `${formatMonthDay(box.nextStageOn)}${daysText(box.daysLeft)}` : '—',
  })
  if (box.stage !== 'INACTIVE') rows.push({ label: '최근 백업', value: backupText(box) })
  return rows
})

const stageInfo = computed(() => {
  const stage = service.value?.lifecycle.stage
  return stage && stage !== 'ACTIVE' ? STAGE_INFO[stage] : null
})

// 실패한 작업은 HTTP 오류가 아니라 lastOperation으로 남습니다(API 명세서 정리 API).
const lastFailure = computed(() => {
  const detail = service.value
  const last = detail?.lastOperation
  if (!detail || detail.currentOperation || last?.status !== 'FAILED') return null
  const detailText = last.detail ? ` 원인: ${last.detail}` : ''
  return `${formatMonthDayTime(last.finishedAt)} ${OPERATION_LABEL[last.operation]}에 실패했습니다.${detailText} 실패 단계는 처리 이력에서 확인하세요.`
})

// 정리 작업(OPS-06 중지, OPS-07 재시작, LC-03 보관, LC-04 복구)과 연장(LC-02). 버튼은 allowedActions에 있는 것만 그립니다(api.md §4).
// 중지·보관은 사유가 필수이고 500자까지입니다(기능 명세서 9.3.11). 재시작·복구·연장은 확인만 받습니다.
// 연장은 바로 끝나는 요청(200)이라 결과 기록(done·failed)을 기다리지 않습니다.
type LifecycleAction = Extract<AppAction, 'STOP' | 'RESTART' | 'ARCHIVE' | 'RESTORE' | 'EXTEND'>

const ACTION_ORDER: LifecycleAction[] = ['RESTART', 'RESTORE', 'ARCHIVE', 'EXTEND', 'STOP']

const ACTIONS: Record<
  LifecycleAction,
  {
    button: string
    title: string
    submit: string
    destructive: boolean
    /** 확인 문구. 앞에 서비스 이름이 붙습니다. */
    description: string
    /** 사유 칸 이름. null이면 사유를 받지 않습니다. */
    reasonLabel: string | null
    placeholder: string
    start: (projectId: number, reason: string) => Promise<unknown>
    started: string
    /** 비동기 작업(202)의 결과 기록. 바로 끝나는 요청이면 없습니다. */
    done?: { type: LifecycleEventType; text: string }
    failed?: { type: LifecycleEventType; text: string }
  }
> = {
  STOP: {
    button: '서비스 중지',
    title: '서비스 중지',
    submit: '중지',
    destructive: true,
    description:
      '을(를) 중지합니다. 주소를 중지 안내 화면으로 바꾸고, 앱 타입에 따라 데이터를 백업한 뒤 실행을 멈춥니다.',
    reasonLabel: '중지 사유',
    placeholder: '예: 사용 부서 요청으로 중지',
    start: stopService,
    started: '중지를 시작했습니다.',
    done: { type: 'STOPPED', text: '중지를 마쳤습니다.' },
    failed: { type: 'STOP_FAILED', text: '중지하지 못했습니다.' },
  },
  RESTART: {
    button: '서비스 재시작',
    title: '서비스 재시작',
    submit: '재시작',
    destructive: false,
    description:
      '을(를) 다시 켭니다. 실행을 재개하고 기동을 확인한 뒤 주소를 다시 엽니다. 기동 확인까지 최대 약 6분 걸립니다.',
    reasonLabel: null,
    placeholder: '',
    start: (projectId) => restartService(projectId),
    started: '재시작을 요청했습니다.',
    done: { type: 'RESTARTED', text: '재시작을 마쳤습니다.' },
    failed: { type: 'RESTART_FAILED', text: '재시작하지 못했습니다.' },
  },
  ARCHIVE: {
    button: '서비스 보관',
    title: '서비스 보관',
    submit: '보관',
    destructive: true,
    description:
      '을(를) 보관합니다. 실행 자원(정적 앱은 정적 파일)을 지우고, 데이터·설정·백업은 폐기 전까지 남깁니다. 다시 쓰려면 복구해야 합니다.',
    reasonLabel: '보관 사유',
    placeholder: '예: 사용 종료 확인',
    start: archiveService,
    started: '보관을 시작했습니다.',
    done: { type: 'ARCHIVED', text: '보관을 마쳤습니다.' },
    failed: { type: 'ARCHIVE_FAILED', text: '보관하지 못했습니다.' },
  },
  RESTORE: {
    button: '서비스 복구',
    title: '서비스 복구',
    submit: '복구',
    destructive: false,
    description:
      '을(를) 복구합니다. 보존된 산출물로 다시 배포하고 기동을 확인한 뒤 주소를 다시 엽니다. 데이터는 보관 때 지우지 않았으므로 백업에서 되살리지 않습니다.',
    reasonLabel: null,
    placeholder: '',
    start: (projectId) => restoreService(projectId),
    started: '복구를 시작했습니다.',
    done: { type: 'RESTORED', text: '복구를 마쳤습니다.' },
    failed: { type: 'RESTORE_FAILED', text: '복구하지 못했습니다.' },
  },
  EXTEND: {
    button: '사용 기간 연장',
    title: '사용 기간 연장',
    submit: '연장',
    destructive: false,
    description:
      '의 사용 기한을 지금부터 90일 뒤로 바꿉니다. 비활성이면 풀리고, 담당자에게 연장 완료 알림이 갑니다.',
    reasonLabel: null,
    placeholder: '',
    start: (projectId) => extendService(projectId),
    started: '사용 기간을 90일 연장했습니다.',
  },
}

const REASON_MAX_LENGTH = 500
const dialogAction = ref<LifecycleAction | null>(null)
const actionReason = ref('')
const reasonError = ref<string | null>(null)
const actionError = ref<string | null>(null)
const submitting = ref(false)
const notice = ref<{ text: string; failed: boolean } | null>(null)

const visibleActions = computed(() =>
  ACTION_ORDER.filter((action) => service.value?.allowedActions.includes(action)),
)

const history = useLifecycleEvents(computed(() => props.projectId))

// 202는 "시작됨"이므로, 진행 중이던 작업이 끝나면 처리 이력의 마지막 기록으로 결과를 알립니다(api.md §4).
// 상태와 할 수 있는 동작이 바뀌었으므로 상세도 다시 불러옵니다.
watch(history.inProgress, (now, before) => {
  if (!before || now) return
  const latest = history.latestOperationEvent.value
  for (const info of Object.values(ACTIONS)) {
    if (info.done && latest?.type === info.done.type) {
      notice.value = { text: info.done.text, failed: false }
    }
    if (info.failed && latest?.type === info.failed.type) {
      notice.value = {
        text: `${info.failed.text} 처리 이력에서 실패 단계를 확인하세요.`,
        failed: true,
      }
    }
  }
  load()
})

function setDialog(action: LifecycleAction, open: boolean) {
  // 요청 중에는 닫지 않습니다. 닫히면 실패를 볼 수 없고, 다시 열어 같은 요청을 보낼 수 있습니다.
  if (!open && submitting.value) return
  dialogAction.value = open ? action : null
  if (open) {
    actionReason.value = ''
    reasonError.value = null
    actionError.value = null
  }
}

async function submitAction(action: LifecycleAction) {
  const info = ACTIONS[action]
  const reason = actionReason.value.trim()
  if (info.reasonLabel && !reason) {
    reasonError.value = `${info.reasonLabel}를 입력하세요.`
    return
  }
  if (info.reasonLabel && reason.length > REASON_MAX_LENGTH) {
    reasonError.value = `${info.reasonLabel}는 ${REASON_MAX_LENGTH}자까지 쓸 수 있습니다.`
    return
  }
  submitting.value = true
  reasonError.value = null
  actionError.value = null
  notice.value = null
  try {
    await info.start(props.projectId, reason)
    dialogAction.value = null
    notice.value = {
      text: info.done ? `${info.started} 진행 상황은 처리 이력에서 확인하세요.` : info.started,
      failed: false,
    }
    await Promise.all([history.reload(), load()])
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'reason') : undefined
    if (field) {
      reasonError.value = field.reason
    } else if (error instanceof ApiError && error.status === 409) {
      // 409: 다른 작업이 먼저 시작됐거나 상태가 바뀌었으므로 다시 불러옵니다(api.md §3).
      // 다시 불러오면 버튼(allowedActions)이 사라질 수 있으므로 대화상자를 닫고 안내를 화면 위쪽에 둡니다.
      dialogAction.value = null
      notice.value = { text: errorMessage(error, '서비스를 찾을 수 없습니다.'), failed: true }
      await Promise.all([history.reload(), load()])
    } else {
      actionError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
    }
  } finally {
    submitting.value = false
  }
}

// 담당 현업자 변경(OPS-12, 기능 명세서 9.1.8). 후보는 회원 검색(OPS-13)으로 찾고, 퇴사자는 검색에서 빠집니다.
const ownerDialogOpen = ref(false)
const ownerKeyword = ref('')
const ownerCandidates = ref<MemberSearchItem[] | null>(null)
const ownerSearching = ref(false)
const ownerSearchError = ref<string | null>(null)
const selectedOwnerId = ref<number | null>(null)
const ownerError = ref<string | null>(null)
const ownerSubmitting = ref(false)

const canChangeOwner = computed(
  () => service.value?.allowedActions.includes('CHANGE_OWNER') ?? false,
)

function setOwnerDialog(open: boolean) {
  // 요청 중에는 닫지 않습니다(다른 작업 대화상자와 같은 이유).
  if (!open && ownerSubmitting.value) return
  ownerDialogOpen.value = open
  if (open) {
    ownerKeyword.value = ''
    ownerCandidates.value = null
    ownerSearchError.value = null
    selectedOwnerId.value = null
    ownerError.value = null
  }
}

async function searchOwners() {
  const keyword = ownerKeyword.value.trim()
  if (!keyword) {
    ownerSearchError.value = '이름이나 사번을 입력하세요.'
    return
  }
  ownerSearching.value = true
  ownerSearchError.value = null
  try {
    ownerCandidates.value = await searchMembers(keyword)
    selectedOwnerId.value = null
  } catch (error) {
    ownerCandidates.value = null
    ownerSearchError.value = errorMessage(error)
  } finally {
    ownerSearching.value = false
  }
}

async function submitOwner() {
  const ownerId = selectedOwnerId.value
  if (ownerId === null) return
  ownerSubmitting.value = true
  ownerError.value = null
  notice.value = null
  try {
    const result = await changeOwner(props.projectId, ownerId)
    ownerDialogOpen.value = false
    // 배포 플랫폼 내부 API(S15P31A406-237) 전에는 PROJ-06이 가짜라 상세의 담당자가 그대로이므로 함께 알립니다. 연동되면 뒷문장을 지웁니다.
    notice.value = {
      text:
        `담당 현업자를 바꿨습니다. 새 담당자: ${result.owner.name} · ${result.owner.employeeNo}. ` +
        '배포 플랫폼 연동 전이라 실제 담당자는 아직 바뀌지 않고, 처리 이력과 알림만 남습니다.',
      failed: false,
    }
    await Promise.all([history.reload(), load()])
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'ownerId') : undefined
    if (field) {
      ownerError.value = field.reason
    } else if (error instanceof ApiError && error.status === 409) {
      // 409: 중지됐거나 다른 작업이 시작됐으므로 다시 불러옵니다. 버튼이 사라질 수 있어 안내를 화면 위쪽에 둡니다.
      ownerDialogOpen.value = false
      notice.value = { text: errorMessage(error, '서비스를 찾을 수 없습니다.'), failed: true }
      await Promise.all([history.reload(), load()])
    } else if (error instanceof ApiError && error.status === 502) {
      // 502: 배포 플랫폼이 담당자를 바꾸지 못했고, 운영 관리도 기록·알림을 남기지 않았습니다(API 명세서 OPS-12).
      ownerError.value = `담당자를 바꾸지 못해 그대로 두었습니다. ${errorMessage(error)}`
    } else {
      ownerError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
    }
  } finally {
    ownerSubmitting.value = false
  }
}

// 리소스·오류 탭(OPS-03·04)은 같은 환경과 기간을 고릅니다.
const RANGES: MetricsRange[] = ['1h', '24h', '7d']
const RANGE_LABEL: Record<MetricsRange, string> = { '1h': '1시간', '24h': '24시간', '7d': '7일' }
const tab = ref('resource')
const selectedEnv = ref<Env | null>(null)
const selectedRange = ref<MetricsRange>('24h')

// 앱이 바뀌면 백엔드가 있는 앱은 리소스 탭, 없는 앱은 오류 탭부터 보여 줍니다.
// 고른 환경이 없거나 사라졌으면 첫 환경(PROD가 있으면 PROD)을 고릅니다.
watch(service, (detail, before) => {
  if (detail && detail.projectId !== before?.projectId) {
    tab.value = hasBackend.value ? 'resource' : 'errors'
  }
  const envs = detail?.environments.map((env) => env.env) ?? []
  if (selectedEnv.value === null || !envs.includes(selectedEnv.value)) {
    selectedEnv.value = envs[0] ?? null
  }
})

// 성능 지표(OPS-03). 기능 명세서 9.1.6: 합계와 pod별 선, 데이터 없는 구간은 끊고, 상한은 점선입니다.
type MetricKey = Exclude<keyof MetricsPoint, 'at'>
const METRIC_CHARTS: { key: MetricKey; label: string; unit: string; digits: number }[] = [
  { key: 'requestsPerSecond', label: 'TPS', unit: '', digits: 1 },
  { key: 'avgResponseMs', label: '평균 응답 시간', unit: ' ms', digits: 0 },
  { key: 'cpuMillicores', label: 'CPU', unit: 'm', digits: 0 },
  { key: 'memoryMiB', label: '메모리', unit: ' MiB', digits: 0 },
]
// 첫 색은 앱 합계, 나머지는 pod별로 돌려 씁니다. 이웃한 pod가 비슷한 색(청록·초록)이 되지 않게 순서를 섞었습니다.
const TOTAL_COLOR = { stroke: 'stroke-chart-1', swatch: 'bg-chart-1' }
const POD_COLORS = [
  { stroke: 'stroke-chart-2', swatch: 'bg-chart-2' },
  { stroke: 'stroke-chart-4', swatch: 'bg-chart-4' },
  { stroke: 'stroke-chart-3', swatch: 'bg-chart-3' },
  { stroke: 'stroke-chart-5', swatch: 'bg-chart-5' },
]
const CHART_WIDTH = 300
const CHART_HEIGHT = 100

const metrics = ref<ServiceMetrics | null>(null)
const metricsError = ref<string | null>(null)

let metricsSeq = 0

async function loadMetrics() {
  const seq = ++metricsSeq
  const env = selectedEnv.value
  if (!hasBackend.value || env === null) {
    metrics.value = null
    return
  }
  try {
    const data = await getServiceMetrics(props.projectId, env, selectedRange.value)
    if (seq !== metricsSeq) return
    metrics.value = data
    metricsError.value = null
  } catch (error) {
    if (seq !== metricsSeq) return
    metrics.value = null
    metricsError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
  }
}

watch([() => service.value?.projectId, hasBackend, selectedEnv, selectedRange], loadMetrics)

// 리소스 탭을 열어 두면 운영 현황과 같이 30초마다(Prometheus 수집 간격) 다시 불러옵니다.
// 다른 탭을 보거나 브라우저 탭이 숨겨지면 멈추고, 다시 보이면 바로 최신 값으로 맞춥니다.
const METRICS_REFRESH_MS = 30_000
const visibility = useDocumentVisibility()
const metricsLive = computed(() => tab.value === 'resource' && visibility.value === 'visible')
const metricsRefresh = useIntervalFn(() => void loadMetrics(), METRICS_REFRESH_MS, {
  immediate: false,
})

watch(
  metricsLive,
  (live, wasLive) => {
    if (!live) {
      metricsRefresh.pause()
      return
    }
    if (wasLive === false) void loadMetrics()
    metricsRefresh.resume()
  },
  { immediate: true },
)

// pod가 하나뿐이면 합계와 같은 선이라 합계만 그립니다.
const series = computed(() => {
  const data = metrics.value
  if (!data) return []
  const total = { name: '앱 합계', points: data.points, ...TOTAL_COLOR }
  if (data.pods.length < 2) return [total]
  const pods = data.pods.map((pod, index) => ({
    name: pod.pod ?? 'pod',
    points: pod.points,
    ...(POD_COLORS[index % POD_COLORS.length] ?? TOTAL_COLOR),
  }))
  return [total, ...pods]
})

function formatMetric(value: number, digits: number, unit: string): string {
  return `${formatNumber(Number(value.toFixed(digits)))}${unit}`
}

/** 값이 없는 점에서 선을 끊습니다. 앞뒤가 빈 점 하나는 길이 0인 선이라 둥근 끝으로 점처럼 보입니다. */
function linePath(values: (number | null)[], top: number): string {
  const step = values.length > 1 ? CHART_WIDTH / (values.length - 1) : 0
  const parts: string[] = []
  let drawing = false
  values.forEach((value, index) => {
    if (value === null) {
      drawing = false
      return
    }
    const x = (index * step).toFixed(1)
    const y = (CHART_HEIGHT - (value / top) * CHART_HEIGHT).toFixed(1)
    parts.push(drawing ? `L${x} ${y}` : `M${x} ${y} L${x} ${y}`)
    drawing = true
  })
  return parts.join(' ')
}

const charts = computed(() => {
  const data = metrics.value
  if (!data) return []
  return METRIC_CHARTS.map(({ key, label, unit, digits }) => {
    const lines = series.value.map((line) => ({
      ...line,
      values: line.points.map((point) => point[key]),
    }))
    // 상한은 pod 하나 기준이라 CPU·메모리에만 있습니다(기능 명세서 9.1.6).
    const limit =
      key === 'cpuMillicores' || key === 'memoryMiB' ? (data.limits?.[key] ?? null) : null
    const values = lines.flatMap((line) => line.values).filter((value) => value !== null)
    // 가장 큰 값(상한 포함)이 그래프 위 끝에 붙지 않게 10% 여유를 둡니다. 모두 0이면 0으로 나누지 않게 1로 둡니다.
    const scale = Math.max(limit ?? 0, ...values)
    const top = scale > 0 ? scale * 1.1 : 1
    // 지금·평균·최대는 앱 합계 선의 값입니다. 값이 없는 점은 빼고 셉니다.
    const totals = data.points.map((point) => point[key]).filter((value) => value !== null)
    const current = totals[totals.length - 1]
    const summary = (value: number | undefined) =>
      value === undefined ? '—' : formatMetric(value, digits, unit)
    return {
      key,
      label,
      empty: values.length === 0,
      current: summary(current),
      average: summary(
        totals.length > 0
          ? totals.reduce((sum, value) => sum + value, 0) / totals.length
          : undefined,
      ),
      peak: summary(totals.length > 0 ? Math.max(...totals) : undefined),
      limitY: limit === null ? null : CHART_HEIGHT - (limit / top) * CHART_HEIGHT,
      lines: lines.map((line) => ({
        name: line.name,
        stroke: line.stroke,
        d: linePath(line.values, top),
      })),
    }
  })
})

const timeRange = computed(() => {
  const points = metrics.value?.points ?? []
  const first = points[0]
  const last = points[points.length - 1]
  return first && last
    ? { from: formatMonthDayTime(first.at), to: formatMonthDayTime(last.at) }
    : null
})

// 오류(OPS-04, 기능 명세서 9.1.7). 오류 탭을 열었을 때만 불러옵니다.
const errors = ref<ServiceErrors | null>(null)
const errorsError = ref<string | null>(null)

let errorsSeq = 0

async function loadErrors() {
  const seq = ++errorsSeq
  const env = selectedEnv.value
  if (tab.value !== 'errors') return
  if (env === null) {
    errors.value = null
    return
  }
  try {
    const data = await getServiceErrors(props.projectId, env, selectedRange.value)
    if (seq !== errorsSeq) return
    errors.value = data
    errorsError.value = null
  } catch (error) {
    if (seq !== errorsSeq) return
    errors.value = null
    errorsError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
  }
}

watch([() => service.value?.projectId, tab, selectedEnv, selectedRange], loadErrors)

// 한쪽만 실패하면 그 영역에 안내합니다(api.md §3).
const countsWarning = computed(
  () => errors.value?.warnings.find((warning) => warning.source === 'COUNTS')?.message ?? null,
)
const logsWarning = computed(
  () => errors.value?.warnings.find((warning) => warning.source === 'LOGS')?.message ?? null,
)

const errorCounts = computed(() => {
  const points = errors.value?.points ?? []
  const first = points[0]
  const last = points[points.length - 1]
  if (!first || !last) return null
  const counts = points.map((point) => point.count)
  const peak = Math.max(...counts)
  return {
    d: linePath(counts, peak > 0 ? peak * 1.1 : 1),
    peak: formatNumber(peak),
    from: formatMonthDayTime(first.at),
    to: formatMonthDayTime(last.at),
  }
})

// 활용도(OPS-05, 기능 명세서 9.2.2). 환경을 고르지 않으면 DEV·PROD 합산이고, 활용도 탭을 열었을 때만 불러옵니다.
const USAGE_RANGES: UsageRange[] = ['7d', '30d', '90d']
const USAGE_RANGE_LABEL: Record<UsageRange, string> = { '7d': '7일', '30d': '30일', '90d': '90일' }
const usageEnv = ref<Env | null>(null)
const usageRange = ref<UsageRange>('30d')
const usage = ref<ServiceUsage | null>(null)
const usageError = ref<string | null>(null)

const usageEnvOptions = computed(() => [
  { value: null, label: '전체' },
  ...(service.value?.environments ?? []).map((env) => ({ value: env.env, label: env.env })),
])

let usageSeq = 0

async function loadUsage() {
  const seq = ++usageSeq
  if (tab.value !== 'usage') return
  try {
    const data = await getServiceUsage(props.projectId, usageRange.value, usageEnv.value)
    if (seq !== usageSeq) return
    usage.value = data
    usageHover.value = null
    usageError.value = null
  } catch (error) {
    if (seq !== usageSeq) return
    usage.value = null
    // 활용도는 관리자·승인자만 봅니다(기능 명세서 9.4.2). 담당 현업자도 403입니다.
    usageError.value =
      error instanceof ApiError && error.status === 403
        ? '활용도는 관리자·승인자만 볼 수 있습니다.'
        : errorMessage(error, '서비스를 찾을 수 없습니다.')
  }
}

// 다른 앱으로 옮기면 전체(합산)부터 보여 줍니다.
watch(
  () => service.value?.projectId,
  () => {
    usageEnv.value = null
  },
)
watch([() => service.value?.projectId, tab, usageEnv, usageRange], loadUsage)

// 일별 사용자 수 그래프(S15P31A406-276). 막대·보조선만 SVG로 늘려 그리고, 눈금·날짜·숫자·툴팁은 HTML로 얹어 글자가 찌그러지지 않게 합니다.
const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']

function weekday(date: string): string {
  return WEEKDAYS[new Date(`${date}T00:00:00`).getDay()] ?? ''
}

/** 눈금 간격. 0·간격·간격×2 세 눈금이 가장 큰 값을 덮도록 1·2·5 단위에서 가장 작은 값을 고릅니다. */
function usageStep(peak: number): number {
  for (let scale = 1; ; scale *= 10) {
    for (const base of [1, 2, 5]) {
      if (base * scale * 2 >= peak) return base * scale
    }
  }
}

/** 마우스를 올린 막대의 순서. 그 막대만 진하게 두고 툴팁을 띄웁니다. */
const usageHover = ref<number | null>(null)

const usageChart = computed(() => {
  const days = usage.value?.days ?? []
  if (days.length === 0) return null
  const counts = days.map((day) => day.userCount)
  const peak = Math.max(...counts)
  const peakDay = days[counts.indexOf(peak)]
  const average = counts.reduce((sum, count) => sum + count, 0) / days.length
  const step = usageStep(peak)
  // 그래프 높이에 대한 비율(%)입니다. 맨 위 눈금이 100%입니다.
  const ratio = (value: number) => (value / (step * 2)) * 100
  const slot = 100 / days.length
  // 날짜는 7일이면 매일(요일은 아랫줄), 30일이면 월요일마다, 90일이면 2주마다 적습니다.
  let mondays = 0
  const bars = days.map((day, index) => {
    const label = `${formatMonthDay(day.date)}(${weekday(day.date)})`
    let tick: string | null = null
    if (days.length <= 7) {
      tick = formatMonthDay(day.date)
    } else if (weekday(day.date) === '월') {
      if (days.length <= 31 || mondays % 2 === 0) tick = formatMonthDay(day.date)
      mondays += 1
    }
    return {
      date: day.date,
      title: `${label} ${formatNumber(day.userCount)}명`,
      count: `${formatNumber(day.userCount)}명`,
      zero: day.userCount === 0,
      left: index * slot,
      center: index * slot + slot / 2,
      width: slot,
      height: ratio(day.userCount),
      tick,
      tickWeekday: days.length <= 7 ? `(${weekday(day.date)})` : null,
    }
  })
  return {
    empty: peak === 0,
    // 막대가 7개 이하면 막대 위에 숫자를 바로 적습니다. 더 많으면 툴팁으로만 보여 줍니다.
    showCounts: days.length <= 7,
    average: average.toFixed(1),
    averageTop: 100 - ratio(average),
    peakDay: peakDay ? `${formatMonthDay(peakDay.date)} · ${formatNumber(peak)}명` : '—',
    ticks: [step * 2, step, 0].map((value) => ({
      label: `${formatNumber(value)}명`,
      top: 100 - ratio(value),
    })),
    bars,
  }
})

const hoveredUsageBar = computed(() =>
  usageHover.value === null ? null : (usageChart.value?.bars[usageHover.value] ?? null),
)

watch(
  () => props.projectId,
  () => {
    service.value = null
    loadError.value = null
    notice.value = null
    load()
  },
  { immediate: true },
)
</script>

<template>
  <template v-if="service">
    <PageHeader :title="service.name" :breadcrumbs="BREADCRUMBS">
      <template #description>
        <div class="flex flex-wrap items-center gap-1.5">
          <span class="text-caption text-muted-foreground">{{ TYPE_LABEL[service.type] }}</span>
          <StatusBadge :tone="STATUS_INFO[service.status].tone">
            {{ STATUS_INFO[service.status].label }}
          </StatusBadge>
          <StatusBadge v-if="service.reviewing" tone="warning">심사 중</StatusBadge>
          <StatusBadge v-if="service.lifecycle.stage === 'INACTIVE'" tone="warning">
            비활성
          </StatusBadge>
          <StatusBadge v-if="service.currentOperation" tone="info">
            {{ OPERATION_LABEL[service.currentOperation.operation] }} 진행 중
          </StatusBadge>
        </div>
      </template>
      <template #actions>
        <div class="flex flex-wrap items-center gap-2">
          <Dialog v-if="canChangeOwner" :open="ownerDialogOpen" @update:open="setOwnerDialog">
            <DialogTrigger as-child>
              <Button
                variant="secondary"
                size="lg"
                :disabled="
                  history.inProgress.value || submitting || service.currentOperation !== null
                "
              >
                담당 현업자 변경
              </Button>
            </DialogTrigger>
            <DialogContent class="sm:max-w-[500px]">
              <DialogHeader>
                <DialogTitle class="text-lg font-bold">담당 현업자 변경</DialogTitle>
                <DialogDescription>
                  {{ service.name }}의 담당 현업자를 바꿉니다. 이전·새 담당자에게 알림이 갑니다.
                  지금 담당자: {{ service.owner.name }} · {{ service.owner.employeeNo }}
                </DialogDescription>
              </DialogHeader>
              <form class="flex gap-2" @submit.prevent="searchOwners">
                <Input
                  id="owner-keyword"
                  v-model="ownerKeyword"
                  aria-label="새 담당자 검색어"
                  placeholder="이름 또는 사번"
                />
                <Button type="submit" variant="secondary" :disabled="ownerSearching">
                  {{ ownerSearching ? '찾는 중…' : '검색' }}
                </Button>
              </form>
              <p v-if="ownerSearchError" class="text-caption text-danger" role="alert">
                {{ ownerSearchError }}
              </p>
              <p
                v-else-if="ownerCandidates && ownerCandidates.length === 0"
                class="text-caption text-muted-foreground"
              >
                찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
              </p>
              <ul
                v-else-if="ownerCandidates"
                class="flex max-h-64 flex-col gap-1.5 overflow-y-auto"
                aria-label="새 담당자 후보"
              >
                <li v-for="member in ownerCandidates" :key="member.memberId">
                  <Button
                    variant="outline"
                    :disabled="member.memberId === service.owner.memberId"
                    :aria-pressed="selectedOwnerId === member.memberId"
                    :class="
                      cn(
                        'h-auto w-full justify-between py-2',
                        selectedOwnerId === member.memberId && 'ring-2 ring-brand',
                      )
                    "
                    @click="selectedOwnerId = member.memberId"
                  >
                    <span>{{ member.name }} · {{ member.employeeNo }}</span>
                    <span
                      v-if="member.memberId === service.owner.memberId"
                      class="text-caption text-muted-foreground"
                    >
                      지금 담당자
                    </span>
                  </Button>
                </li>
              </ul>
              <p v-if="ownerError" class="text-danger" role="alert">{{ ownerError }}</p>
              <DialogFooter>
                <Button
                  variant="secondary"
                  :disabled="ownerSubmitting"
                  @click="setOwnerDialog(false)"
                >
                  취소
                </Button>
                <Button
                  :disabled="ownerSubmitting || selectedOwnerId === null"
                  @click="submitOwner"
                >
                  {{ ownerSubmitting ? '요청 중…' : '변경' }}
                </Button>
              </DialogFooter>
            </DialogContent>
          </Dialog>
          <AlertDialog
            v-for="action in visibleActions"
            :key="action"
            :open="dialogAction === action"
            @update:open="(open: boolean) => setDialog(action, open)"
          >
            <AlertDialogTrigger as-child>
              <Button
                :variant="ACTIONS[action].destructive ? 'destructive' : 'default'"
                size="lg"
                :disabled="
                  history.inProgress.value || submitting || service.currentOperation !== null
                "
              >
                {{ ACTIONS[action].button }}
              </Button>
            </AlertDialogTrigger>
            <AlertDialogContent class="sm:max-w-[500px]">
              <AlertDialogHeader>
                <AlertDialogTitle class="text-lg font-bold">
                  {{ ACTIONS[action].title }}
                </AlertDialogTitle>
                <AlertDialogDescription>
                  {{ service.name }}{{ ACTIONS[action].description }}
                  <span v-if="action === 'STOP' && service.reviewing">
                    진행 중인 공개 심사 요청은 자동 취소됩니다.
                  </span>
                </AlertDialogDescription>
              </AlertDialogHeader>
              <div v-if="ACTIONS[action].reasonLabel" class="flex flex-col gap-1.5">
                <label for="action-reason" class="font-medium">
                  {{ ACTIONS[action].reasonLabel }}
                </label>
                <Textarea
                  id="action-reason"
                  v-model="actionReason"
                  :maxlength="REASON_MAX_LENGTH"
                  :aria-invalid="reasonError ? true : undefined"
                  :aria-describedby="
                    reasonError ? 'action-reason-help action-reason-error' : 'action-reason-help'
                  "
                  :placeholder="ACTIONS[action].placeholder"
                />
                <p id="action-reason-help" class="text-caption text-muted-foreground">
                  {{ actionReason.length }} / {{ REASON_MAX_LENGTH }}자
                </p>
                <p
                  v-if="reasonError"
                  id="action-reason-error"
                  class="text-caption text-danger"
                  role="alert"
                >
                  {{ reasonError }}
                </p>
              </div>
              <p v-if="actionError" class="text-danger" role="alert">{{ actionError }}</p>
              <AlertDialogFooter>
                <AlertDialogCancel variant="secondary" :disabled="submitting">
                  취소
                </AlertDialogCancel>
                <Button
                  :variant="ACTIONS[action].destructive ? 'destructive' : 'default'"
                  :disabled="submitting"
                  @click="submitAction(action)"
                >
                  {{ submitting ? '요청 중…' : ACTIONS[action].submit }}
                </Button>
              </AlertDialogFooter>
            </AlertDialogContent>
          </AlertDialog>
        </div>
      </template>
    </PageHeader>

    <p
      v-if="notice"
      :class="notice.failed ? 'text-danger' : 'text-success'"
      :role="notice.failed ? 'alert' : 'status'"
    >
      {{ notice.text }}
    </p>
    <p
      v-if="lastFailure"
      class="rounded-lg bg-danger-soft px-4 py-3 text-danger-soft-foreground"
      role="status"
    >
      {{ lastFailure }}
    </p>

    <SectionCard>
      <dl class="grid grid-cols-2 gap-x-6 gap-y-3 md:grid-cols-4">
        <div class="flex flex-col gap-0.5">
          <dt class="text-caption text-muted-foreground">담당자</dt>
          <dd class="flex items-center gap-1.5">
            {{ service.owner.name }} · {{ service.owner.employeeNo }}
            <StatusBadge v-if="service.owner.retired" tone="neutral">퇴사</StatusBadge>
          </dd>
        </div>
        <div v-for="item in infoItems" :key="item.label" class="flex flex-col gap-0.5">
          <dt class="text-caption text-muted-foreground">{{ item.label }}</dt>
          <dd :class="cn('break-all', item.mono && 'font-mono text-caption')">{{ item.value }}</dd>
        </div>
      </dl>
    </SectionCard>

    <div v-if="service.environments.length > 0" class="grid gap-4 md:grid-cols-2">
      <SectionCard v-for="env in service.environments" :key="env.env" :title="env.env">
        <template #actions>
          <StatusBadge :tone="HEALTH_INFO[env.health].tone">{{ healthText(env) }}</StatusBadge>
        </template>
        <dl class="grid grid-cols-[max-content_minmax(0,1fr)] gap-x-6 gap-y-2">
          <dt class="text-muted-foreground">산출물</dt>
          <dd class="font-mono text-caption break-all">{{ env.artifact }}</dd>
          <template v-if="hasBackend">
            <dt class="text-muted-foreground">마지막 정상</dt>
            <dd class="tabular-nums">{{ timeText(env.lastHealthyAt) }}</dd>
            <dt class="text-muted-foreground">마지막 검사</dt>
            <dd class="tabular-nums">
              {{ timeText(healthByEnv[env.env]?.lastCheckedAt ?? null) }}
            </dd>
          </template>
          <dt class="text-muted-foreground">주소</dt>
          <dd class="break-all">
            <a
              :href="env.url"
              target="_blank"
              rel="noopener noreferrer"
              class="text-primary hover:underline"
            >
              {{ env.url }}
            </a>
          </dd>
          <dt class="text-muted-foreground">마지막 배포</dt>
          <dd class="tabular-nums">{{ timeText(env.lastDeployedAt) }}</dd>
        </dl>
      </SectionCard>
    </div>
    <p v-else class="text-muted-foreground">배포된 환경이 없습니다.</p>
    <p v-if="healthError" class="text-caption text-danger" role="alert">
      헬스 정보를 불러오지 못했습니다. {{ healthError }}
    </p>

    <SectionCard v-if="stageInfo" title="정리 상태">
      <template #actions>
        <StatusBadge :tone="stageInfo.tone">{{ stageInfo.label }}</StatusBadge>
      </template>
      <dl class="grid grid-cols-2 gap-x-6 gap-y-3 md:grid-cols-4">
        <div v-for="row in lifecycleRows" :key="row.label" class="flex flex-col gap-0.5">
          <dt class="text-caption text-muted-foreground">{{ row.label }}</dt>
          <dd class="tabular-nums">{{ row.value }}</dd>
        </div>
      </dl>
      <p v-if="service.lifecycle.autoStopHalted" class="text-caption text-muted-foreground">
        자동 정리 중단 중이라 현업자 알림과 자동 중지를 건너뜁니다.
      </p>
    </SectionCard>

    <SectionCard>
      <Tabs v-model="tab">
        <TabsList>
          <TabsTrigger v-if="hasBackend" value="resource">리소스</TabsTrigger>
          <TabsTrigger value="errors">오류</TabsTrigger>
          <TabsTrigger value="usage">활용도</TabsTrigger>
        </TabsList>

        <div
          v-if="tab !== 'usage' && service.environments.length > 0"
          class="flex flex-wrap items-center justify-between gap-2 pt-2"
        >
          <div class="flex gap-1.5" role="group" aria-label="환경">
            <Button
              v-for="env in service.environments"
              :key="env.env"
              variant="secondary"
              size="sm"
              :aria-pressed="selectedEnv === env.env"
              :class="selectedEnv === env.env && 'ring-2 ring-brand'"
              @click="selectedEnv = env.env"
            >
              {{ env.env }}
            </Button>
          </div>
          <div class="flex gap-1.5" role="group" aria-label="기간">
            <Button
              v-for="range in RANGES"
              :key="range"
              variant="secondary"
              size="sm"
              :aria-pressed="selectedRange === range"
              :class="selectedRange === range && 'ring-2 ring-brand'"
              @click="selectedRange = range"
            >
              {{ RANGE_LABEL[range] }}
            </Button>
          </div>
        </div>

        <TabsContent v-if="hasBackend" value="resource" class="flex flex-col gap-4 pt-2 text-body">
          <p v-if="metricsError" class="text-danger" role="alert">{{ metricsError }}</p>
          <template v-else-if="metrics">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <ul v-if="series.length > 1" class="flex flex-wrap gap-4 text-caption">
                <li v-for="line in series" :key="line.name" class="flex items-center gap-1.5">
                  <span :class="cn('h-0.5 w-4', line.swatch)" aria-hidden="true" />
                  {{ line.name }}
                </li>
              </ul>
              <span class="ml-auto text-xs text-muted-foreground">30초마다 갱신</span>
            </div>
            <div class="grid gap-4 md:grid-cols-2">
              <figure
                v-for="chart in charts"
                :key="chart.key"
                class="flex flex-col gap-2 rounded-lg border p-4"
              >
                <figcaption class="flex items-baseline justify-between">
                  <span class="text-caption text-muted-foreground">{{ chart.label }}</span>
                  <span class="font-bold tabular-nums">{{ chart.current }}</span>
                </figcaption>
                <p
                  v-if="chart.empty"
                  class="flex h-28 items-center justify-center text-caption text-muted-foreground"
                >
                  이 기간에 수집된 지표가 없습니다.
                </p>
                <svg
                  v-else
                  :viewBox="`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`"
                  preserveAspectRatio="none"
                  class="h-28 w-full overflow-visible"
                  role="img"
                  :aria-label="`${chart.label} 그래프, 현재 ${chart.current}, 평균 ${chart.average}, 최대 ${chart.peak}`"
                >
                  <line
                    v-if="chart.limitY !== null"
                    x1="0"
                    :x2="CHART_WIDTH"
                    :y1="chart.limitY"
                    :y2="chart.limitY"
                    class="stroke-danger"
                    stroke-dasharray="4 4"
                    vector-effect="non-scaling-stroke"
                  />
                  <path
                    v-for="line in chart.lines"
                    :key="line.name"
                    :d="line.d"
                    fill="none"
                    :class="line.stroke"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    vector-effect="non-scaling-stroke"
                  />
                </svg>
                <div
                  v-if="timeRange"
                  class="flex justify-between text-caption text-muted-foreground tabular-nums"
                >
                  <span>{{ timeRange.from }}</span>
                  <span>평균 {{ chart.average }} · 최대 {{ chart.peak }}</span>
                  <span>{{ timeRange.to }}</span>
                </div>
              </figure>
            </div>
          </template>
          <LoadingRegion
            v-else-if="selectedEnv !== null"
            label="리소스를 불러오는 중"
            class="gap-4"
          >
            <Skeleton class="h-40 w-full" />
            <Skeleton class="h-40 w-full" />
          </LoadingRegion>
        </TabsContent>

        <TabsContent value="errors" class="flex flex-col gap-4 pt-2 text-body">
          <p v-if="errorsError" class="text-danger" role="alert">{{ errorsError }}</p>
          <template v-else-if="errors">
            <figure class="flex flex-col gap-2 rounded-lg border p-4">
              <figcaption class="flex items-baseline justify-between">
                <span class="text-caption text-muted-foreground">5xx 건수</span>
                <span class="font-bold tabular-nums">
                  {{ errors.total5xx === null ? '—' : `${formatNumber(errors.total5xx)}건` }}
                </span>
              </figcaption>
              <p v-if="!hasBackend" class="text-caption text-muted-foreground">
                해당 없음. 5xx 건수는 백엔드가 있는 앱만 셉니다.
              </p>
              <p v-else-if="countsWarning" class="text-caption text-danger" role="alert">
                {{ countsWarning }}
              </p>
              <template v-else-if="errorCounts">
                <svg
                  :viewBox="`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`"
                  preserveAspectRatio="none"
                  class="h-28 w-full overflow-visible"
                  role="img"
                  :aria-label="`5xx 건수 그래프, 최대 ${errorCounts.peak}건`"
                >
                  <path
                    :d="errorCounts.d"
                    fill="none"
                    class="stroke-danger"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    vector-effect="non-scaling-stroke"
                  />
                </svg>
                <div class="flex justify-between text-caption text-muted-foreground tabular-nums">
                  <span>{{ errorCounts.from }}</span>
                  <span>최대 {{ errorCounts.peak }}건</span>
                  <span>{{ errorCounts.to }}</span>
                </div>
              </template>
            </figure>

            <section class="flex flex-col gap-2" aria-labelledby="recent-errors-title">
              <h4 id="recent-errors-title" class="text-caption text-muted-foreground">
                최근 오류 로그 · 최신 50건
              </h4>
              <p v-if="logsWarning" class="text-caption text-danger" role="alert">
                {{ logsWarning }}
              </p>
              <p
                v-else-if="errors.recentErrors.length === 0"
                class="text-caption text-muted-foreground"
              >
                이 기간에 오류 로그가 없습니다.
              </p>
              <ol
                v-else
                class="max-h-80 overflow-y-auto rounded-lg bg-code px-4 py-3 font-mono text-caption text-code-foreground"
              >
                <li
                  v-for="(log, index) in errors.recentErrors"
                  :key="`${log.at}-${index}`"
                  class="break-all"
                >
                  <span class="mr-3 text-code-muted tabular-nums">
                    {{ formatMonthDayTime(log.at) }}
                  </span>
                  <span class="mr-3 text-code-error">{{ log.source }}</span>
                  {{ log.message }}
                </li>
              </ol>
            </section>
          </template>
          <LoadingRegion v-else-if="selectedEnv !== null" label="오류를 불러오는 중" class="gap-4">
            <Skeleton class="h-32 w-full" />
            <Skeleton class="h-24 w-full" />
          </LoadingRegion>
        </TabsContent>
        <TabsContent value="usage" class="flex flex-col gap-4 pt-2 text-body">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex gap-1.5" role="group" aria-label="활용도 환경">
              <Button
                v-for="option in usageEnvOptions"
                :key="option.label"
                variant="secondary"
                size="sm"
                :aria-pressed="usageEnv === option.value"
                :class="usageEnv === option.value && 'ring-2 ring-brand'"
                @click="usageEnv = option.value"
              >
                {{ option.label }}
              </Button>
            </div>
            <div class="flex gap-1.5" role="group" aria-label="활용도 기간">
              <Button
                v-for="range in USAGE_RANGES"
                :key="range"
                variant="secondary"
                size="sm"
                :aria-pressed="usageRange === range"
                :class="usageRange === range && 'ring-2 ring-brand'"
                @click="usageRange = range"
              >
                {{ USAGE_RANGE_LABEL[range] }}
              </Button>
            </div>
          </div>

          <p v-if="usageError" class="text-danger" role="alert">{{ usageError }}</p>
          <template v-else-if="usage && usageChart">
            <dl class="grid grid-cols-2 gap-4 lg:grid-cols-4">
              <div class="flex flex-col gap-1 rounded-lg border p-4">
                <dt class="text-caption text-muted-foreground">기간 사용자 수</dt>
                <dd class="font-bold tabular-nums">{{ formatNumber(usage.totalUsers) }}명</dd>
              </div>
              <div class="flex flex-col gap-1 rounded-lg border p-4">
                <dt class="text-caption text-muted-foreground">하루 평균</dt>
                <dd class="font-bold tabular-nums">{{ usageChart.average }}명</dd>
              </div>
              <div class="flex flex-col gap-1 rounded-lg border p-4">
                <dt class="text-caption text-muted-foreground">가장 많은 날</dt>
                <dd class="font-bold tabular-nums">
                  {{ usageChart.empty ? '—' : usageChart.peakDay }}
                </dd>
              </div>
              <div class="flex flex-col gap-1 rounded-lg border p-4">
                <dt class="text-caption text-muted-foreground">마지막 접속</dt>
                <dd class="font-bold tabular-nums">
                  {{
                    usage.lastAccessedAt ? formatMonthDayTime(usage.lastAccessedAt) : '접속 없음'
                  }}
                </dd>
              </div>
            </dl>
            <figure class="flex flex-col gap-2 rounded-lg border p-4">
              <figcaption class="flex items-baseline justify-between">
                <span class="text-caption text-muted-foreground">일별 사용자 수</span>
                <span class="text-caption text-muted-foreground">관리자·승인자 접속 제외</span>
              </figcaption>
              <p
                v-if="usageChart.empty"
                class="flex h-28 items-center justify-center text-caption text-muted-foreground"
              >
                이 기간에 접속이 없습니다.
              </p>
              <div v-else class="flex gap-2 text-caption text-muted-foreground tabular-nums">
                <!-- 왼쪽 눈금 -->
                <div class="relative h-40 w-10 shrink-0" aria-hidden="true">
                  <span
                    v-for="tick in usageChart.ticks"
                    :key="tick.label"
                    class="absolute right-0 -translate-y-1/2 whitespace-nowrap"
                    :style="{ top: `${tick.top}%` }"
                  >
                    {{ tick.label }}
                  </span>
                </div>
                <div class="min-w-0 flex-1">
                  <div class="relative h-40" @mouseleave="usageHover = null">
                    <svg
                      viewBox="0 0 100 100"
                      preserveAspectRatio="none"
                      class="absolute inset-0 size-full overflow-visible"
                      role="img"
                      :aria-label="`일별 사용자 수 그래프, 하루 평균 ${usageChart.average}명, 가장 많은 날 ${usageChart.peakDay}`"
                    >
                      <line
                        v-for="tick in usageChart.ticks"
                        :key="tick.label"
                        x1="0"
                        x2="100"
                        :y1="tick.top"
                        :y2="tick.top"
                        class="stroke-border"
                        vector-effect="non-scaling-stroke"
                      />
                      <g v-for="(bar, index) in usageChart.bars" :key="bar.date">
                        <!-- 0명인 날은 비워 두지 않고 바닥에 회색 줄로 표시합니다. -->
                        <rect
                          :x="bar.left + bar.width * 0.15"
                          :width="bar.width * 0.7"
                          :y="bar.zero ? 98.5 : 100 - bar.height"
                          :height="bar.zero ? 1.5 : bar.height"
                          :class="bar.zero ? 'fill-muted-foreground/40' : 'fill-chart-1'"
                          :opacity="usageHover === null || usageHover === index ? 1 : 0.45"
                        />
                        <rect
                          :x="bar.left"
                          :width="bar.width"
                          y="0"
                          height="100"
                          fill="transparent"
                          data-usage-day
                          @mouseenter="usageHover = index"
                        >
                          <title>{{ bar.title }}</title>
                        </rect>
                      </g>
                      <line
                        x1="0"
                        x2="100"
                        :y1="usageChart.averageTop"
                        :y2="usageChart.averageTop"
                        class="stroke-muted-foreground"
                        stroke-dasharray="4 4"
                        vector-effect="non-scaling-stroke"
                      />
                    </svg>
                    <template v-if="usageChart.showCounts">
                      <span
                        v-for="bar in usageChart.bars"
                        :key="`count-${bar.date}`"
                        class="pointer-events-none absolute -translate-x-1/2 text-foreground"
                        :style="{ left: `${bar.center}%`, bottom: `calc(${bar.height}% + 2px)` }"
                      >
                        {{ bar.count }}
                      </span>
                    </template>
                    <div
                      v-if="hoveredUsageBar"
                      role="tooltip"
                      class="pointer-events-none absolute z-10 -translate-x-1/2 rounded-md border bg-background px-2 py-1 whitespace-nowrap text-foreground shadow-sm"
                      :style="{
                        left: `${Math.min(Math.max(hoveredUsageBar.center, 12), 88)}%`,
                        bottom: `calc(${hoveredUsageBar.height}% + ${usageChart.showCounts ? 22 : 6}px)`,
                      }"
                    >
                      {{ hoveredUsageBar.title }}
                    </div>
                  </div>
                  <!-- 날짜 -->
                  <div
                    :class="cn('relative mt-1', usageChart.showCounts ? 'h-9' : 'h-5')"
                    aria-hidden="true"
                    data-usage-ticks
                  >
                    <template v-for="bar in usageChart.bars" :key="`tick-${bar.date}`">
                      <span
                        v-if="bar.tick"
                        class="absolute flex -translate-x-1/2 flex-col items-center leading-tight whitespace-nowrap"
                        :style="{ left: `${bar.center}%` }"
                      >
                        <span>{{ bar.tick }}</span>
                        <span v-if="bar.tickWeekday">{{ bar.tickWeekday }}</span>
                      </span>
                    </template>
                  </div>
                </div>
                <!-- 평균 점선의 이름은 막대와 겹치지 않게 오른쪽 바깥에 둡니다. -->
                <div class="relative h-40 w-16 shrink-0" aria-hidden="true">
                  <span
                    class="absolute left-0 -translate-y-1/2 whitespace-nowrap"
                    :style="{ top: `${usageChart.averageTop}%` }"
                  >
                    평균 {{ usageChart.average }}명
                  </span>
                </div>
              </div>
            </figure>
          </template>
          <LoadingRegion v-else label="활용도를 불러오는 중" class="gap-4">
            <div class="grid grid-cols-2 gap-4 lg:grid-cols-4">
              <Skeleton v-for="item in 4" :key="item" class="h-20" />
            </div>
            <Skeleton class="h-40 w-full" />
          </LoadingRegion>
        </TabsContent>
      </Tabs>
    </SectionCard>

    <SectionCard title="처리 이력">
      <template v-if="history.inProgress.value" #actions>
        <StatusBadge tone="info">작업 진행 중</StatusBadge>
      </template>
      <LifecycleTimeline
        :events="history.events.value"
        :error="history.error.value"
        :loading="history.loading.value"
      />
    </SectionCard>
  </template>

  <p v-else-if="loadError" class="text-danger" role="alert">{{ loadError }}</p>

  <LoadingRegion v-else label="서비스를 불러오는 중">
    <SkeletonPageHeader action />
    <SkeletonCard :header="false" :lines="0">
      <div class="grid grid-cols-2 gap-x-6 gap-y-3 md:grid-cols-4">
        <div v-for="item in 4" :key="item" class="flex flex-col gap-1.5">
          <Skeleton class="h-4 w-14" />
          <Skeleton class="h-5 w-28" />
        </div>
      </div>
    </SkeletonCard>
    <div class="grid gap-4 md:grid-cols-2">
      <SkeletonCard :lines="4" />
      <SkeletonCard :lines="4" />
    </div>
    <SkeletonCard :header="false" :lines="0">
      <Skeleton class="h-9 w-64" />
      <Skeleton class="h-48 w-full" />
    </SkeletonCard>
  </LoadingRegion>
</template>
