<script setup lang="ts">
import { useDocumentVisibility, useIntervalFn } from '@vueuse/core'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { memberLabel } from '@/lib/member'
import type { Env, LifecycleEventType } from '@/api/lifecycle'
import type {
  AppAction,
  EnvironmentDetail,
  EnvironmentHealth,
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
  deleteService,
  extendService,
  getRestartCheck,
  restartService,
  restoreService,
  revertDevRelease,
  stopService,
  type RestartCheck,
} from '@/api/lifecycle'
import { useLifecycleEvents } from '@/composables/useLifecycleEvents'
import {
  formatDate,
  formatHourMinute,
  formatMonthDay,
  formatMonthDayTime,
  formatNumber,
} from '@/lib/format'
import LifecycleTimeline from '@/components/common/LifecycleTimeline.vue'
import AppDatabaseCard from '@/components/service/AppDatabaseCard.vue'
import AppDetailFrame from '@/components/service/AppDetailFrame.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import LoadingRegion from '@/components/common/skeleton/LoadingRegion.vue'
import SkeletonCard from '@/components/common/skeleton/SkeletonCard.vue'
import SkeletonPageHeader from '@/components/common/skeleton/SkeletonPageHeader.vue'
import StatusBadge, { type StatusTone } from '@/components/common/StatusBadge.vue'
import {
  HEALTH_INFO,
  OPERATION_LABEL,
  STATUS_INFO,
  TYPE_LABEL,
} from '@/components/common/serviceLabels'

const props = defineProps<{
  projectId: number
}>()

const BREADCRUMBS = [{ label: '운영 현황', to: { name: 'service-list' } }]

// 운영 상세와 앱 상세(배포 포털 앱 상세 iframe)를 탭으로 바꿉니다(S15P31A406-497).
// 페이지 이동 없이 view 쿼리만 바꾸고, 앱 상세는 ?view=app, 운영 상세는 쿼리 없음입니다.
type DetailView = 'ops' | 'app'
const route = useRoute()
const router = useRouter()
const detailView = computed<DetailView>({
  get: () => (route.query.view === 'app' ? 'app' : 'ops'),
  set: (view) => {
    void router.replace({ query: { ...route.query, view: view === 'app' ? 'app' : undefined } })
  },
})

// 정리 박스(기능 명세서 9.1.3). 가동 중(ACTIVE)이면 박스를 그리지 않습니다.
const STAGE_INFO: Record<
  Exclude<Stage, 'ACTIVE'>,
  { label: string; tone: StatusTone; enteredOn: string; nextStageOn: string }
> = {
  INACTIVE: {
    label: '미접속',
    tone: 'warning',
    enteredOn: '예고 시작일',
    nextStageOn: '중단 예정일',
  },
  STOPPED: { label: '중단', tone: 'disabled', enteredOn: '중단일', nextStageOn: '삭제 예정일' },
  // 정리 2단계(ADR 0033) 전에 보관된 앱. 중단 앱과 같이 다룹니다(재시작만 없음).
  ARCHIVED: { label: '중단', tone: 'disabled', enteredOn: '중단일', nextStageOn: '삭제 예정일' },
  DISPOSED: {
    label: '삭제',
    tone: 'disabled',
    enteredOn: '삭제일',
    nextStageOn: '이전 백업 만료일',
  },
}

const service = ref<ServiceDetail | null>(null)
const loadError = ref<string | null>(null)
/** 보이던 상세를 다시 불러오다 실패한 이유. 일시 오류 하나로 상세와 방금 띄운 안내를 지우지 않습니다. */
const reloadError = ref<string | null>(null)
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
    reloadError.value = null
    loadRestartCheck(seq)
  } else if (service.value) {
    reloadError.value = `최신 상세를 불러오지 못해 이전 내용을 보여 줍니다. ${errorMessage(detail.reason, '서비스를 찾을 수 없습니다.')}`
  } else {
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
  // 백업은 비활성으로 데이터를 지우기 직전에 만듭니다(기능 명세서 9.3.5).
  if (box.stage === 'STOPPED' || box.stage === 'DISPOSED')
    rows.push({ label: '보관한 데이터 백업', value: backupText(box) })
  return rows
})

// 미접속 단계는 화면에 보이지 않습니다(S15P31A406-364). 정리 박스는 중단·비활성일 때만 그립니다.
const stageInfo = computed(() => {
  const stage = service.value?.lifecycle.stage
  return stage && stage !== 'ACTIVE' && stage !== 'INACTIVE' ? STAGE_INFO[stage] : null
})

// 실패한 작업은 HTTP 오류가 아니라 lastOperation으로 남습니다(API 명세서 정리 API).
const lastFailure = computed(() => {
  const detail = service.value
  const last = detail?.lastOperation
  if (!detail || detail.currentOperation || last?.status !== 'FAILED') return null
  const detailText = last.detail ? ` 원인: ${last.detail}` : ''
  return `${formatMonthDayTime(last.finishedAt)} ${OPERATION_LABEL[last.operation]}에 실패했습니다.${detailText} 실패 단계는 처리 이력에서 확인하세요.`
})

// 정리 작업(OPS-06 중단, OPS-07 재시작, LC-04 백업 복구)과 연장(LC-02). 버튼은 allowedActions에 있는 것만 그립니다(api.md §4).
// 중단은 사유가 필수이고 500자까지입니다(기능 명세서 9.3.11). 재시작·복구·연장은 확인만 받습니다.
// 연장은 바로 끝나는 요청(200)이라 결과 기록(done·failed)을 기다리지 않습니다.
type LifecycleAction = Extract<AppAction, 'STOP' | 'RESTART' | 'RESTORE' | 'DELETE' | 'EXTEND'>

const ACTION_ORDER: LifecycleAction[] = ['RESTORE', 'RESTART', 'EXTEND', 'STOP', 'DELETE']

const ACTIONS: Record<
  LifecycleAction,
  {
    button: string
    /** 제목 옆 아이콘 버튼의 아이콘(ICONS.md 이름) */
    icon: string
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
    button: '서비스 중단',
    icon: 'stop-circle',
    title: '서비스 중단',
    submit: '중단',
    destructive: true,
    description:
      '을(를) 중단합니다. 데이터를 백업한 뒤 실행과 DB 공간을 회수합니다. 코드와 복구 설정은 보관하며, 중단 후 90일이 지나면 저장소와 백업을 포함한 전용 리소스를 영구 삭제합니다.',
    reasonLabel: '중단 사유',
    placeholder: '예: 사용 부서 요청으로 중단',
    start: stopService,
    started: '중단을 시작했습니다.',
    done: { type: 'STOPPED', text: '중단을 마쳤습니다.' },
    failed: { type: 'STOP_FAILED', text: '중단하지 못했습니다.' },
  },
  RESTART: {
    button: '서비스 복구',
    icon: 'play-circle',
    title: '서비스 복구',
    submit: '복구',
    destructive: false,
    description:
      '을(를) 보관한 데이터와 기존 버전으로 복구합니다. 정상 동작을 확인한 뒤 주소를 열고 중단 백업을 삭제합니다. 복구 공간이 부족하거나 기동에 실패하면 백업을 보관합니다.',
    reasonLabel: null,
    placeholder: '',
    start: (projectId) => restartService(projectId),
    started: '복구를 요청했습니다.',
    done: { type: 'RESTARTED', text: '복구를 마쳤습니다.' },
    failed: { type: 'RESTART_FAILED', text: '복구하지 못했습니다.' },
  },
  RESTORE: {
    button: '백업으로 복구',
    icon: 'clock-rewind',
    title: '백업으로 복구',
    submit: '복구',
    destructive: false,
    description:
      '을(를) 비활성화 때 만든 백업으로 복구합니다. 앱 데이터를 되살리고 중단 상태로 돌리며, 재시작하면 다시 쓸 수 있습니다. 복구한 날부터 90일 안에 실행을 재개하지 않으면 전용 리소스를 영구 삭제합니다.',
    reasonLabel: null,
    placeholder: '',
    start: (projectId) => restoreService(projectId),
    started: '백업 복구를 요청했습니다.',
    done: { type: 'RESTORED', text: '백업 복구를 마쳤습니다. 재시작하면 다시 쓸 수 있습니다.' },
    failed: { type: 'RESTORE_FAILED', text: '백업으로 복구하지 못했습니다.' },
  },
  DELETE: {
    button: '서비스 삭제',
    icon: 'trash-01',
    title: '서비스 영구 삭제',
    submit: '영구 삭제',
    destructive: true,
    description:
      '의 저장소·이미지·데이터 백업과 전용 리소스를 영구 삭제합니다. 삭제 후에는 복구할 수 없습니다.',
    reasonLabel: '삭제 사유',
    placeholder: '예: 업무 종료로 영구 삭제',
    start: deleteService,
    started: '영구 삭제를 시작했습니다.',
    done: { type: 'DISPOSED', text: '서비스와 전용 리소스를 삭제했습니다.' },
    failed: { type: 'DISPOSE_FAILED', text: '삭제하지 못했습니다.' },
  },
  EXTEND: {
    button: '사용 기간 연장',
    icon: 'calendar-plus-01',
    title: '사용 기간 연장',
    submit: '연장',
    destructive: false,
    description:
      '의 사용 기한을 지금부터 90일 뒤로 바꿉니다. 자동 중단 대상에서 빠지고, 담당자에게 연장 완료 알림이 갑니다.',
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
/** 재시작 전 점검(ERR-SVC-03)이 알려 준, 띄울 수 없는 환경 하나의 이유와 할 일입니다(S15P31A406-398). */
interface RestartBlocker {
  env: string
  reason: string
}
const notice = ref<{ text: string; failed: boolean; details?: RestartBlocker[] } | null>(null)

/** 재시작 전 점검이 알려 준 환경 이름입니다. */
const RESTART_ENV_LABELS: Record<string, string> = { DEV: '확인용 주소', PROD: '공개 주소' }

function restartBlockers(error: ApiError): RestartBlocker[] {
  if (error.code !== 'ERR-SVC-03') return []
  return error.fields.map((f) => ({
    env: RESTART_ENV_LABELS[f.field] ?? f.field,
    reason: f.reason,
  }))
}

const visibleActions = computed(() =>
  ACTION_ORDER.filter((action) => service.value?.allowedActions.includes(action)),
)

// 재시작 전 점검(OPS-20, S15P31A406-399). 복구할 수 있는 앱이면 미리 물어, 띄울 수 없는 환경이 있으면 복구 버튼을 막고 이유와 할 일을 보여 줍니다.
// 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시켜야 켜집니다. 묻지 못하면 막지 않고, 복구 요청이 같은 점검을 다시 합니다.
const restartCheck = ref<RestartCheck | null>(null)

async function loadRestartCheck(seq: number) {
  restartCheck.value = null
  const detail = service.value
  if (!detail?.allowedActions.includes('RESTART') || detail.currentOperation) return
  try {
    const check = await getRestartCheck(props.projectId)
    if (seq === loadSeq) restartCheck.value = check
  } catch {
    // 점검을 못 받아도 복구 버튼은 그대로 둡니다.
  }
}

const restartBlocked = computed(() => restartCheck.value?.ready === false)
const pendingRestartBlockers = computed(() =>
  (restartCheck.value?.blockers ?? []).map((b) => ({
    env: RESTART_ENV_LABELS[b.env] ?? b.env,
    reason: `${b.reason} ${b.action}`,
  })),
)

function actionDisabled(action: LifecycleAction): boolean {
  return (
    history.inProgress.value ||
    submitting.value ||
    service.value?.currentOperation != null ||
    (action === 'RESTART' && restartBlocked.value)
  )
}

// 실패한 release 정리(OPS-21, S15P31A406-399). 확인용 주소가 실패한 확인용 배포를 가리키면 마지막 정상 release로 되돌립니다.
// 관리자 화면(할 수 있는 작업이 있는 앱)이고 확인용 주소가 있을 때만 둡니다. 되돌릴 것이 없으면 서버가 이유와 함께 거절합니다.
const revertDialogOpen = ref(false)
const revertSubmitting = ref(false)
const revertError = ref<string | null>(null)
const canRevertDevRelease = computed(
  () =>
    (service.value?.allowedActions.length ?? 0) > 0 &&
    (service.value?.environments.some((env) => env.env === 'DEV') ?? false),
)

function setRevertDialog(open: boolean) {
  if (!open && revertSubmitting.value) return
  revertDialogOpen.value = open
  if (open) revertError.value = null
}

async function submitRevert() {
  revertSubmitting.value = true
  revertError.value = null
  notice.value = null
  try {
    const result = await revertDevRelease(props.projectId)
    revertDialogOpen.value = false
    notice.value = {
      text: `확인용 주소를 마지막으로 정상 기동한 release(${result.revertedTo})로 되돌렸습니다. 정리한 release: ${result.revertedFrom}`,
      failed: false,
    }
    await load()
  } catch (error) {
    if (error instanceof ApiError && error.status === 409) {
      // 409: 되돌릴 것이 없거나 작업·심사·배포가 진행 중입니다. 배포 플랫폼이 준 이유를 화면 위쪽 안내로 보여 줍니다.
      revertDialogOpen.value = false
      notice.value = {
        text: error.fields[0]?.reason ?? errorMessage(error, '서비스를 찾을 수 없습니다.'),
        failed: true,
      }
      await load()
    } else {
      revertError.value = errorMessage(error, '서비스를 찾을 수 없습니다.')
    }
  } finally {
    revertSubmitting.value = false
  }
}

const history = useLifecycleEvents(computed(() => props.projectId))

// 202는 "시작됨"이므로, 진행 중이던 작업이 끝나면 처리 이력의 마지막 기록으로 결과를 알립니다(api.md §4).
// 상태와 할 수 있는 동작이 바뀌었으므로 상세도 다시 불러옵니다.
history.onFinished(() => {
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
      notice.value = {
        text: errorMessage(error, '서비스를 찾을 수 없습니다.'),
        failed: true,
        details: restartBlockers(error),
      }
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

// 제목 옆 운영 동작은 아이콘 버튼으로 두고, 이름은 aria-label과 마우스를 올리거나 포커스하면 아래에 뜨는 팝오버(x-tooltip)로 알립니다(S15P31A406-497).
interface HeaderAction {
  id: string
  label: string
  icon: string
  color: 'neutral' | 'primary' | 'error'
  disabled: boolean
  open: () => void
}

const headerActions = computed<HeaderAction[]>(() => {
  const s = service.value
  if (!s) return []
  const busy = history.inProgress.value || submitting.value || s.currentOperation !== null
  const items: HeaderAction[] = []
  if (canChangeOwner.value)
    items.push({
      id: 'change-owner',
      label: '담당 현업자 변경',
      icon: 'user-edit',
      color: 'neutral',
      disabled: busy,
      open: () => setOwnerDialog(true),
    })
  if (canRevertDevRelease.value)
    items.push({
      id: 'revert-release',
      label: '실패한 release 정리',
      icon: 'reverse-left',
      color: 'neutral',
      disabled: busy || revertSubmitting.value,
      open: () => setRevertDialog(true),
    })
  for (const action of visibleActions.value)
    items.push({
      id: action.toLowerCase(),
      label: ACTIONS[action].button,
      icon: ACTIONS[action].icon,
      color: ACTIONS[action].destructive ? 'error' : 'primary',
      disabled: actionDisabled(action),
      open: () => setDialog(action, true),
    })
  return items
})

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
    ownerSearchError.value = '이름·사번·부서·이메일을 입력하세요.'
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
    notice.value = {
      text: `담당 현업자를 바꿨습니다. 새 담당자: ${result.owner.name}.`,
      failed: false,
    }
    await Promise.all([history.reload(), load()])
  } catch (error) {
    const field =
      error instanceof ApiError ? error.fields.find((f) => f.field === 'ownerId') : undefined
    if (field) {
      ownerError.value = field.reason
    } else if (error instanceof ApiError && error.status === 409) {
      // 409: 중단됐거나 다른 작업이 시작됐으므로 다시 불러옵니다. 버튼이 사라질 수 있어 안내를 화면 위쪽에 둡니다.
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
// 첫 색은 앱 합계(primary), 나머지는 pod별로 차트 색(--q-chart-color-*)을 돌려 씁니다. 색 값은 아래 <style>의 클래스에 있습니다.
const TOTAL_COLOR = { stroke: 'chart-line--total', swatch: 'chart-swatch--total' }
const POD_COLORS = [
  { stroke: 'chart-line--1', swatch: 'chart-swatch--1' },
  { stroke: 'chart-line--4', swatch: 'chart-swatch--4' },
  { stroke: 'chart-line--3', swatch: 'chart-swatch--3' },
  { stroke: 'chart-line--5', swatch: 'chart-swatch--5' },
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

// 환경·기간을 바꾸면 새 응답이 올 때까지 이전 환경의 차트를 보이지 않습니다. 30초 갱신 때는 지우지 않습니다.
watch([() => service.value?.projectId, hasBackend, selectedEnv, selectedRange], () => {
  metrics.value = null
  loadMetrics()
})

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

watch([() => service.value?.projectId, selectedEnv, selectedRange], () => {
  errors.value = null
  errorHover.value = null
})
watch([() => service.value?.projectId, tab, selectedEnv, selectedRange], loadErrors)

// 한쪽만 실패하면 그 영역에 안내합니다(api.md §3).
const countsWarning = computed(
  () => errors.value?.warnings.find((warning) => warning.source === 'COUNTS')?.message ?? null,
)
const logsWarning = computed(
  () => errors.value?.warnings.find((warning) => warning.source === 'LOGS')?.message ?? null,
)
const logCountsWarning = computed(
  () => errors.value?.warnings.find((warning) => warning.source === 'LOG_COUNTS')?.message ?? null,
)

/** 상태 코드별 건수를 `503 2`처럼 보여 줄 목록으로 바꿉니다. 응답이 상태 코드 순으로 줍니다. */
function statusCounts(byStatus: Record<string, number> | null | undefined): string[] {
  return Object.entries(byStatus ?? {}).map(([status, count]) => `${status} ${formatNumber(count)}`)
}

/** 점 간격마다의 건수를 선 그래프로 그릴 값입니다. 점이 없으면 null입니다. */
function countChart(points: { at: string; count: number }[]) {
  const first = points[0]
  const last = points[points.length - 1]
  if (!first || !last) return null
  const counts = points.map((point) => point.count)
  const peak = Math.max(...counts)
  return {
    d: linePath(counts, peak > 0 ? peak * 1.1 : 1),
    length: points.length,
    peak: formatNumber(peak),
    from: formatMonthDayTime(first.at),
    to: formatMonthDayTime(last.at),
  }
}

// 5xx와 오류 로그 건수를 그래프 두 개로 위아래에 나눠 보여 줍니다. 로그 없이 5xx로 답한 경우와
// 200으로 답하고 오류 로그만 남긴 경우를 가르기 위해서입니다(S15P31A406-538).
type ErrorChartKey = 'errors' | 'logs'
const errorCharts = computed(() => {
  const data = errors.value
  if (!data) return []
  return [
    {
      key: 'errors' as ErrorChartKey,
      label: '5xx 건수',
      total: data.total5xx,
      statuses: statusCounts(data.total5xxByStatus),
      note: hasBackend.value ? null : '해당 없음. 5xx 건수는 백엔드가 있는 앱만 셉니다.',
      warning: countsWarning.value,
      lineClass: 'chart-line--error',
      chart: countChart(data.points),
    },
    {
      key: 'logs' as ErrorChartKey,
      label: 'ERROR 로그 건수',
      total: data.totalErrorLogs,
      statuses: [],
      note: null,
      warning: logCountsWarning.value,
      lineClass: 'chart-line--error-log',
      chart: countChart(data.errorLogPoints),
    },
  ]
})

// 그래프 위에 마우스를 올린 점의 시각과 건수(5xx는 상태 코드별 포함)
const errorHover = ref<{ key: ErrorChartKey; index: number } | null>(null)
const hoveredErrorPoint = computed(() => {
  const hover = errorHover.value
  const data = errors.value
  if (!hover || !data) return null
  const points = hover.key === 'errors' ? data.points : data.errorLogPoints
  const point = points[hover.index]
  if (!point) return null
  const ratio = points.length > 1 ? hover.index / (points.length - 1) : 0
  return {
    key: hover.key,
    x: ratio * CHART_WIDTH,
    left: ratio * 100,
    time: formatMonthDayTime(point.at),
    text:
      hover.key === 'errors'
        ? [
            `5xx ${formatNumber(point.count)}건`,
            ...statusCounts(data.points[hover.index]?.byStatus),
          ].join(' · ')
        : `ERROR 로그 ${formatNumber(point.count)}건`,
  }
})

function hoverErrorChart(key: ErrorChartKey, length: number, event: MouseEvent) {
  const plot = event.currentTarget as HTMLElement
  const rect = plot.getBoundingClientRect()
  if (rect.width === 0) return
  const ratio = (event.clientX - rect.left) / rect.width
  errorHover.value = {
    key,
    index: Math.min(length - 1, Math.max(0, Math.round(ratio * (length - 1)))),
  }
}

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
    reloadError.value = null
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
        <x-box auto-layout="row" align="center" wrap contents-gap="xsmall">
          <span>{{ TYPE_LABEL[service.type] }}</span>
          <StatusBadge :tone="STATUS_INFO[service.status].tone">
            {{ STATUS_INFO[service.status].label }}
          </StatusBadge>
          <StatusBadge v-if="service.reviewing" tone="challenge">심사 중</StatusBadge>
          <StatusBadge v-if="service.currentOperation" tone="info">
            {{ OPERATION_LABEL[service.currentOperation.operation] }} 진행 중
          </StatusBadge>
        </x-box>
      </template>
      <template #actions>
        <!-- 누를 수 없는 버튼에도 팝오버가 뜨도록 감싼 자리에 붙입니다. 브라우저 기본 말풍선(title)은 팝오버와 겹치므로 지웁니다.
             오른쪽 끝 버튼의 팝오버는 오른쪽 끝을 버튼에 맞춰 화면 밖으로 넘치지 않게 합니다. -->
        <x-box auto-layout="row" align="center" wrap contents-gap="xsmall">
          <template v-for="(item, index) in headerActions" :key="item.id">
            <span
              :id="`service-action-${item.id}`"
              class="service-action"
              :class="{ 'service-action--disabled': item.disabled }"
            >
              <x-icon-button
                :icon="item.icon"
                :label="item.label"
                :color="item.color"
                :disabled="item.disabled"
                title=""
                @click="item.open()"
              />
            </span>
            <x-tooltip
              :target-id="`service-action-${item.id}`"
              :content="item.label"
              :direction="index === headerActions.length - 1 ? 'bottom-end' : 'bottom'"
            />
          </template>
        </x-box>
      </template>
    </PageHeader>

    <x-modal
      v-if="canChangeOwner"
      :open="ownerDialogOpen"
      title="담당 현업자 변경"
      size="medium"
      @update:open="setOwnerDialog"
    >
      <p class="x-fc--secondary">
        {{ service.name }}의 담당 현업자를 바꿉니다. 이전·새 담당자에게 알림이 갑니다. 지금 담당자:
        {{ memberLabel(service.owner) }}
      </p>
      <form class="owner-search" @submit.prevent="searchOwners">
        <x-text-field
          id="owner-keyword"
          v-model="ownerKeyword"
          class="hp-grow"
          aria-label="새 담당자 검색어"
          placeholder="이름·사번·부서·이메일"
        />
        <x-button type="submit" :disabled="ownerSearching">
          {{ ownerSearching ? '찾는 중…' : '검색' }}
        </x-button>
      </form>
      <p v-if="ownerSearchError" class="x-fc--error" role="alert">
        {{ ownerSearchError }}
      </p>
      <p v-else-if="ownerCandidates && ownerCandidates.length === 0" class="x-fc--secondary">
        찾는 회원이 없습니다. 퇴사자는 나오지 않습니다.
      </p>
      <ul v-else-if="ownerCandidates" class="owner-candidates" aria-label="새 담당자 후보">
        <li v-for="member in ownerCandidates" :key="member.memberId">
          <x-button
            class="hp-width--fil owner-candidate"
            :color="selectedOwnerId === member.memberId ? 'primary' : 'neutral'"
            :disabled="member.memberId === service.owner.memberId"
            :aria-pressed="selectedOwnerId === member.memberId"
            @click="selectedOwnerId = member.memberId"
          >
            <span>{{ memberLabel(member) }} · {{ member.email }}</span>
            <span v-if="member.memberId === service.owner.memberId" class="x-fc--secondary">
              지금 담당자
            </span>
          </x-button>
        </li>
      </ul>
      <p v-if="ownerError" class="x-fc--error" role="alert">{{ ownerError }}</p>
      <template #action>
        <x-button text="취소" :disabled="ownerSubmitting" @click="setOwnerDialog(false)" />
        <x-button
          shape="solid"
          color="primary"
          :disabled="ownerSubmitting || selectedOwnerId === null"
          @click="submitOwner"
        >
          {{ ownerSubmitting ? '요청 중…' : '변경' }}
        </x-button>
      </template>
    </x-modal>

    <x-modal
      v-for="action in visibleActions"
      :key="action"
      :open="dialogAction === action"
      :title="ACTIONS[action].title"
      size="medium"
      alert
      :closable="false"
      @update:open="(open: boolean) => setDialog(action, open)"
    >
      <p>
        {{ service.name }}{{ ACTIONS[action].description }}
        <span v-if="action === 'STOP' && service.reviewing">
          진행 중인 공개 심사 요청은 자동 취소됩니다.
        </span>
      </p>
      <x-box v-if="ACTIONS[action].reasonLabel" contents-gap="xsmall">
        <label for="action-reason" class="hp-fw--medium">
          {{ ACTIONS[action].reasonLabel }}
        </label>
        <x-text-area
          id="action-reason"
          v-model="actionReason"
          :maxlength="REASON_MAX_LENGTH"
          :placeholder="ACTIONS[action].placeholder"
        />
        <p id="action-reason-help" class="x-fc--secondary">
          {{ actionReason.length }} / {{ REASON_MAX_LENGTH }}자
        </p>
        <p v-if="reasonError" id="action-reason-error" class="x-fc--error" role="alert">
          {{ reasonError }}
        </p>
      </x-box>
      <p v-if="actionError" class="x-fc--error" role="alert">{{ actionError }}</p>
      <template #action>
        <x-button text="취소" :disabled="submitting" @click="setDialog(action, false)" />
        <x-button
          shape="solid"
          :color="ACTIONS[action].destructive ? 'error' : 'primary'"
          :disabled="submitting"
          @click="submitAction(action)"
        >
          {{ submitting ? '요청 중…' : ACTIONS[action].submit }}
        </x-button>
      </template>
    </x-modal>

    <x-modal
      v-if="canRevertDevRelease"
      :open="revertDialogOpen"
      title="실패한 release 정리"
      size="medium"
      alert
      :closable="false"
      @update:open="setRevertDialog"
    >
      <p>
        {{ service.name }}의 확인용 주소가 실패한 확인용 배포를 가리키면, 배포 정의를 마지막으로
        정상 기동한 release로 되돌립니다. 실패한 release는 지웁니다. 공개 주소와 앱 상태는 바꾸지
        않습니다.
      </p>
      <p v-if="revertError" class="x-fc--error" role="alert">{{ revertError }}</p>
      <template #action>
        <x-button text="취소" :disabled="revertSubmitting" @click="setRevertDialog(false)" />
        <x-button shape="solid" color="primary" :disabled="revertSubmitting" @click="submitRevert">
          {{ revertSubmitting ? '요청 중…' : '정리' }}
        </x-button>
      </template>
    </x-modal>

    <div
      v-if="restartBlocked && !notice"
      class="notice-box notice-box--warning"
      role="status"
      data-testid="restart-blockers"
    >
      <x-icon icon="alert-triangle" size="sm" class="notice-box__icon" />
      <div class="notice-box__body">
        <p class="notice-box__text">복구하기 전에 할 일이 있어 서비스 복구 버튼을 막았습니다.</p>
        <ul class="notice-box__details">
          <li v-for="detail in pendingRestartBlockers" :key="detail.env + detail.reason">
            <b>{{ detail.env }}</b>
            <span>{{ detail.reason }}</span>
          </li>
        </ul>
      </div>
    </div>

    <div
      v-if="notice"
      class="notice-box"
      :class="notice.failed ? 'notice-box--error' : 'notice-box--success'"
      :role="notice.failed ? 'alert' : 'status'"
    >
      <x-icon
        :icon="notice.failed ? 'alert-circle' : 'check-circle'"
        size="sm"
        class="notice-box__icon"
      />
      <div class="notice-box__body">
        <p class="notice-box__text">{{ notice.text }}</p>
        <ul v-if="notice.details?.length" class="notice-box__details">
          <li v-for="detail in notice.details" :key="detail.env">
            <b>{{ detail.env }}</b>
            <span>{{ detail.reason }}</span>
          </li>
        </ul>
      </div>
    </div>
    <p v-if="reloadError" class="x-fc--error" role="alert">{{ reloadError }}</p>
    <p v-if="lastFailure" class="failure-box" role="status">
      {{ lastFailure }}
    </p>

    <x-tab-box
      :current-tab="detailView"
      label="상세 보기"
      @update:current-tab="detailView = $event === 'app' ? 'app' : 'ops'"
    >
      <x-tab value="ops" label="운영 상세">
        <x-box contents-gap="medium">
          <SectionCard>
            <dl class="info-grid">
              <div class="info-grid__item">
                <dt class="x-fc--secondary">담당자</dt>
                <dd class="info-grid__owner">
                  {{ memberLabel(service.owner) }}
                  <StatusBadge v-if="service.owner.retired" tone="disabled">퇴사</StatusBadge>
                </dd>
              </div>
              <div v-for="item in infoItems" :key="item.label" class="info-grid__item">
                <dt class="x-fc--secondary">{{ item.label }}</dt>
                <dd class="hp-break">{{ item.value }}</dd>
              </div>
            </dl>
          </SectionCard>

          <div v-if="service.environments.length > 0" class="env-grid">
            <SectionCard v-for="env in service.environments" :key="env.env" :title="env.env">
              <template #actions>
                <StatusBadge :tone="HEALTH_INFO[env.health].tone">{{
                  healthText(env)
                }}</StatusBadge>
              </template>
              <dl class="env-list">
                <dt class="x-fc--secondary">산출물</dt>
                <dd class="hp-break">{{ env.artifact }}</dd>
                <template v-if="hasBackend">
                  <dt class="x-fc--secondary">마지막 정상</dt>
                  <dd class="hp-num">{{ timeText(env.lastHealthyAt) }}</dd>
                  <dt class="x-fc--secondary">마지막 검사</dt>
                  <dd class="hp-num">
                    {{ timeText(healthByEnv[env.env]?.lastCheckedAt ?? null) }}
                  </dd>
                </template>
                <dt class="x-fc--secondary">주소</dt>
                <dd class="hp-break">
                  <a
                    :href="env.url"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="x-fc--primary link-underline"
                  >
                    {{ env.url }}
                  </a>
                </dd>
                <dt class="x-fc--secondary">마지막 배포</dt>
                <dd class="hp-num">{{ timeText(env.lastDeployedAt) }}</dd>
              </dl>
            </SectionCard>
          </div>
          <p v-else class="x-fc--secondary">배포된 환경이 없습니다.</p>
          <p v-if="healthError" class="x-fc--error" role="alert">
            헬스 정보를 불러오지 못했습니다. {{ healthError }}
          </p>

          <SectionCard v-if="stageInfo" title="정리 상태">
            <template #actions>
              <StatusBadge :tone="stageInfo.tone">{{ stageInfo.label }}</StatusBadge>
            </template>
            <dl class="info-grid">
              <div v-for="row in lifecycleRows" :key="row.label" class="info-grid__item">
                <dt class="x-fc--secondary">{{ row.label }}</dt>
                <dd class="hp-num">{{ row.value }}</dd>
              </div>
            </dl>
            <p v-if="service.lifecycle.autoStopHalted" class="x-fc--secondary">
              자동 정리가 멈춰 현업자 알림과 자동 중단을 건너뜁니다.
            </p>
          </SectionCard>

          <SectionCard>
            <x-tab-box v-model:current-tab="tab">
              <x-box
                v-if="tab !== 'usage' && service.environments.length > 0"
                auto-layout="row"
                align="center"
                justify="between"
                wrap
                contents-gap="small"
                class="tab-filters"
              >
                <x-box role="group" aria-label="환경" auto-layout="row" contents-gap="xsmall">
                  <x-button
                    v-for="env in service.environments"
                    :key="env.env"
                    size="small"
                    :text="env.env"
                    :shape="selectedEnv === env.env ? 'border' : 'borderless'"
                    :color="selectedEnv === env.env ? 'primary' : 'neutral'"
                    :aria-pressed="selectedEnv === env.env"
                    @click="selectedEnv = env.env"
                  />
                </x-box>
                <x-box role="group" aria-label="기간" auto-layout="row" contents-gap="xsmall">
                  <x-button
                    v-for="range in RANGES"
                    :key="range"
                    size="small"
                    :text="RANGE_LABEL[range]"
                    :shape="selectedRange === range ? 'border' : 'borderless'"
                    :color="selectedRange === range ? 'primary' : 'neutral'"
                    :aria-pressed="selectedRange === range"
                    @click="selectedRange = range"
                  />
                </x-box>
              </x-box>

              <x-tab v-if="hasBackend" value="resource" label="리소스">
                <div class="tab-panel">
                  <p v-if="metricsError" class="x-fc--error" role="alert">{{ metricsError }}</p>
                  <template v-else-if="metrics">
                    <x-box
                      auto-layout="row"
                      align="center"
                      justify="between"
                      wrap
                      contents-gap="small"
                    >
                      <ul v-if="series.length > 1" class="chart-legend">
                        <li v-for="line in series" :key="line.name" class="chart-legend__item">
                          <span class="chart-swatch" :class="line.swatch" aria-hidden="true" />
                          {{ line.name }}
                        </li>
                      </ul>
                      <span class="hp-fs--sm x-fc--secondary chart-refresh">30초마다 갱신</span>
                    </x-box>
                    <div class="chart-grid">
                      <figure v-for="chart in charts" :key="chart.key" class="chart-figure">
                        <figcaption class="chart-figure__caption">
                          <span class="x-fc--secondary">{{ chart.label }}</span>
                          <span class="hp-fw--bold hp-num">{{ chart.current }}</span>
                        </figcaption>
                        <p v-if="chart.empty" class="chart-empty x-fc--secondary">
                          이 기간에 수집된 지표가 없습니다.
                        </p>
                        <svg
                          v-else
                          :viewBox="`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`"
                          preserveAspectRatio="none"
                          class="chart-svg"
                          role="img"
                          :aria-label="`${chart.label} 그래프, 현재 ${chart.current}, 평균 ${chart.average}, 최대 ${chart.peak}`"
                        >
                          <line
                            v-if="chart.limitY !== null"
                            x1="0"
                            :x2="CHART_WIDTH"
                            :y1="chart.limitY"
                            :y2="chart.limitY"
                            class="chart-line--limit"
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
                        <div v-if="timeRange" class="chart-figure__range">
                          <span>{{ timeRange.from }}</span>
                          <span>평균 {{ chart.average }} · 최대 {{ chart.peak }}</span>
                          <span>{{ timeRange.to }}</span>
                        </div>
                      </figure>
                    </div>
                  </template>
                  <LoadingRegion v-else-if="selectedEnv !== null" label="리소스를 불러오는 중">
                    <x-skeleton height="160px" />
                    <x-skeleton height="160px" />
                  </LoadingRegion>
                </div>
              </x-tab>

              <x-tab value="errors" label="오류">
                <div class="tab-panel">
                  <p v-if="errorsError" class="x-fc--error" role="alert">{{ errorsError }}</p>
                  <template v-else-if="errors">
                    <figure v-for="item in errorCharts" :key="item.key" class="chart-figure">
                      <figcaption class="chart-figure__caption error-chart__caption">
                        <span class="x-fc--secondary">{{ item.label }}</span>
                        <span class="error-chart__total">
                          <span class="hp-fw--bold hp-num">
                            {{ item.total === null ? '—' : `${formatNumber(item.total)}건` }}
                          </span>
                          <x-badge
                            v-for="status in item.statuses"
                            :key="status"
                            size="small"
                            color="error"
                            :text="status"
                          />
                        </span>
                      </figcaption>
                      <p v-if="item.note" class="x-fc--secondary">{{ item.note }}</p>
                      <p v-else-if="item.warning" class="x-fc--error" role="alert">
                        {{ item.warning }}
                      </p>
                      <template v-else-if="item.chart">
                        <div
                          class="error-chart__plot"
                          @mousemove="hoverErrorChart(item.key, item.chart.length, $event)"
                          @mouseleave="errorHover = null"
                        >
                          <svg
                            :viewBox="`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`"
                            preserveAspectRatio="none"
                            class="chart-svg"
                            role="img"
                            :aria-label="`${item.label} 그래프, 최대 ${item.chart.peak}건`"
                          >
                            <line
                              v-if="hoveredErrorPoint?.key === item.key"
                              :x1="hoveredErrorPoint.x"
                              :x2="hoveredErrorPoint.x"
                              y1="0"
                              :y2="CHART_HEIGHT"
                              class="error-chart__guide"
                              vector-effect="non-scaling-stroke"
                            />
                            <path
                              :d="item.chart.d"
                              fill="none"
                              :class="item.lineClass"
                              stroke-width="2"
                              stroke-linecap="round"
                              stroke-linejoin="round"
                              vector-effect="non-scaling-stroke"
                            />
                          </svg>
                          <div
                            v-if="hoveredErrorPoint?.key === item.key"
                            role="tooltip"
                            class="error-chart__tooltip hp-fs--sm"
                            :style="{
                              left: `${Math.min(Math.max(hoveredErrorPoint.left, 12), 88)}%`,
                            }"
                          >
                            <span class="x-fc--secondary hp-num">{{ hoveredErrorPoint.time }}</span>
                            <span>{{ hoveredErrorPoint.text }}</span>
                          </div>
                        </div>
                        <div class="chart-figure__range">
                          <span>{{ item.chart.from }}</span>
                          <span>최대 {{ item.chart.peak }}건</span>
                          <span>{{ item.chart.to }}</span>
                        </div>
                      </template>
                    </figure>

                    <section class="error-logs" aria-labelledby="recent-errors-title">
                      <h4 id="recent-errors-title" class="x-fc--secondary error-logs__title">
                        최근 오류 로그 · 최신 50건
                      </h4>
                      <p v-if="logsWarning" class="x-fc--error" role="alert">
                        {{ logsWarning }}
                      </p>
                      <p v-else-if="errors.recentErrors.length === 0" class="x-fc--secondary">
                        이 기간에 오류 로그가 없습니다.
                      </p>
                      <ol v-else class="error-logs__list">
                        <li
                          v-for="(log, index) in errors.recentErrors"
                          :key="`${log.at}-${index}`"
                          class="hp-break"
                        >
                          <span class="error-logs__time">
                            {{ formatMonthDayTime(log.at) }}
                          </span>
                          <span class="error-logs__source">{{ log.source }}</span>
                          {{ log.message }}
                        </li>
                      </ol>
                    </section>
                  </template>
                  <LoadingRegion v-else-if="selectedEnv !== null" label="오류를 불러오는 중">
                    <x-skeleton height="128px" />
                    <x-skeleton height="96px" />
                  </LoadingRegion>
                </div>
              </x-tab>

              <x-tab value="usage" label="활용도">
                <div class="tab-panel">
                  <x-box
                    auto-layout="row"
                    align="center"
                    justify="between"
                    wrap
                    contents-gap="small"
                  >
                    <x-box
                      role="group"
                      aria-label="활용도 환경"
                      auto-layout="row"
                      contents-gap="xsmall"
                    >
                      <x-button
                        v-for="option in usageEnvOptions"
                        :key="option.label"
                        size="small"
                        :text="option.label"
                        :shape="usageEnv === option.value ? 'border' : 'borderless'"
                        :color="usageEnv === option.value ? 'primary' : 'neutral'"
                        :aria-pressed="usageEnv === option.value"
                        @click="usageEnv = option.value"
                      />
                    </x-box>
                    <x-box
                      role="group"
                      aria-label="활용도 기간"
                      auto-layout="row"
                      contents-gap="xsmall"
                    >
                      <x-button
                        v-for="range in USAGE_RANGES"
                        :key="range"
                        size="small"
                        :text="USAGE_RANGE_LABEL[range]"
                        :shape="usageRange === range ? 'border' : 'borderless'"
                        :color="usageRange === range ? 'primary' : 'neutral'"
                        :aria-pressed="usageRange === range"
                        @click="usageRange = range"
                      />
                    </x-box>
                  </x-box>

                  <p v-if="usageError" class="x-fc--error" role="alert">{{ usageError }}</p>
                  <template v-else-if="usage && usageChart">
                    <dl class="usage-summary">
                      <x-card>
                        <dt class="x-fc--secondary">기간 사용자 수</dt>
                        <dd class="hp-fw--bold hp-num">{{ formatNumber(usage.totalUsers) }}명</dd>
                      </x-card>
                      <x-card>
                        <dt class="x-fc--secondary">하루 평균</dt>
                        <dd class="hp-fw--bold hp-num">{{ usageChart.average }}명</dd>
                      </x-card>
                      <x-card>
                        <dt class="x-fc--secondary">가장 많은 날</dt>
                        <dd class="hp-fw--bold hp-num">
                          {{ usageChart.empty ? '—' : usageChart.peakDay }}
                        </dd>
                      </x-card>
                      <x-card>
                        <dt class="x-fc--secondary">마지막 접속</dt>
                        <dd class="hp-fw--bold hp-num">
                          {{
                            usage.lastAccessedAt
                              ? formatMonthDayTime(usage.lastAccessedAt)
                              : '접속 없음'
                          }}
                        </dd>
                      </x-card>
                    </dl>
                    <figure class="chart-figure">
                      <figcaption class="chart-figure__caption">
                        <span class="x-fc--secondary">일별 사용자 수</span>
                        <span class="x-fc--secondary">관리자·승인자 접속 제외</span>
                      </figcaption>
                      <p v-if="usageChart.empty" class="chart-empty x-fc--secondary">
                        이 기간에 접속이 없습니다.
                      </p>
                      <div v-else class="usage-chart">
                        <!-- 왼쪽 눈금 -->
                        <div class="usage-chart__axis" aria-hidden="true">
                          <span
                            v-for="tick in usageChart.ticks"
                            :key="tick.label"
                            class="usage-chart__axis-label"
                            :style="{ top: `${tick.top}%` }"
                          >
                            {{ tick.label }}
                          </span>
                        </div>
                        <div class="usage-chart__body">
                          <div class="usage-chart__plot" @mouseleave="usageHover = null">
                            <svg
                              viewBox="0 0 100 100"
                              preserveAspectRatio="none"
                              class="usage-chart__svg"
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
                                class="usage-chart__grid"
                                vector-effect="non-scaling-stroke"
                              />
                              <g v-for="(bar, index) in usageChart.bars" :key="bar.date">
                                <!-- 0명인 날은 비워 두지 않고 바닥에 회색 줄로 표시합니다. -->
                                <rect
                                  :x="bar.left + bar.width * 0.15"
                                  :width="bar.width * 0.7"
                                  :y="bar.zero ? 98.5 : 100 - bar.height"
                                  :height="bar.zero ? 1.5 : bar.height"
                                  :class="bar.zero ? 'usage-chart__bar--zero' : 'usage-chart__bar'"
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
                                class="usage-chart__average"
                                stroke-dasharray="4 4"
                                vector-effect="non-scaling-stroke"
                              />
                            </svg>
                            <template v-if="usageChart.showCounts">
                              <span
                                v-for="bar in usageChart.bars"
                                :key="`count-${bar.date}`"
                                class="usage-chart__count"
                                :style="{
                                  left: `${bar.center}%`,
                                  bottom: `calc(${bar.height}% + 2px)`,
                                }"
                              >
                                {{ bar.count }}
                              </span>
                            </template>
                            <div
                              v-if="hoveredUsageBar"
                              role="tooltip"
                              class="usage-chart__tooltip"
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
                            class="usage-chart__ticks"
                            :class="{ 'usage-chart__ticks--tall': usageChart.showCounts }"
                            aria-hidden="true"
                            data-usage-ticks
                          >
                            <template v-for="bar in usageChart.bars" :key="`tick-${bar.date}`">
                              <span
                                v-if="bar.tick"
                                class="usage-chart__tick"
                                :style="{ left: `${bar.center}%` }"
                              >
                                <span>{{ bar.tick }}</span>
                                <span v-if="bar.tickWeekday">{{ bar.tickWeekday }}</span>
                              </span>
                            </template>
                          </div>
                        </div>
                        <!-- 평균 점선의 이름은 막대와 겹치지 않게 오른쪽 바깥에 둡니다. -->
                        <div class="usage-chart__legend" aria-hidden="true">
                          <span
                            class="usage-chart__axis-label usage-chart__axis-label--start"
                            :style="{ top: `${usageChart.averageTop}%` }"
                          >
                            평균 {{ usageChart.average }}명
                          </span>
                        </div>
                      </div>
                    </figure>
                  </template>
                  <LoadingRegion v-else label="활용도를 불러오는 중">
                    <div class="usage-summary">
                      <x-skeleton v-for="item in 4" :key="item" height="80px" />
                    </div>
                    <x-skeleton height="160px" />
                  </LoadingRegion>
                </div>
              </x-tab>
            </x-tab-box>
          </SectionCard>

          <!-- 앱 전용 DB를 쓸 수 있는 앱(서버가 있는 앱)만. 카드가 ADB-01을 읽어 앱 DB를 쓸 수 없으면 스스로 숨습니다(S15P31A406-349). -->
          <AppDatabaseCard
            v-if="hasBackend"
            :project-id="service.projectId"
            :app-name="service.name"
          />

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
        </x-box>
      </x-tab>
      <x-tab value="app" label="앱 상세">
        <AppDetailFrame :project-id="service.projectId" :app-name="service.name" />
      </x-tab>
    </x-tab-box>
  </template>

  <p v-else-if="loadError" class="x-fc--error" role="alert">{{ loadError }}</p>

  <LoadingRegion v-else label="서비스를 불러오는 중">
    <SkeletonPageHeader action />
    <SkeletonCard :header="false" :lines="0">
      <div class="info-grid">
        <x-box v-for="item in 4" :key="item" contents-gap="xsmall">
          <x-skeleton width="56px" height="16px" />
          <x-skeleton width="112px" height="20px" />
        </x-box>
      </div>
    </SkeletonCard>
    <div class="env-grid">
      <SkeletonCard :lines="4" />
      <SkeletonCard :lines="4" />
    </div>
    <SkeletonCard :header="false" :lines="0">
      <x-skeleton width="256px" height="36px" />
      <x-skeleton height="192px" />
    </SkeletonCard>
  </LoadingRegion>
</template>

<style scoped>
/* 누를 수 없는 버튼은 포인터 이벤트를 감싼 자리가 받게 해 팝오버를 띄웁니다. */
.service-action {
  display: inline-flex;
  flex: none;
}
.service-action--disabled {
  cursor: not-allowed;
}
.service-action--disabled :deep(.x-icon-button) {
  pointer-events: none;
}
.owner-search {
  display: flex;
  gap: var(--x-spacing-sm);
}
.owner-candidates {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  max-height: 256px;
  overflow-y: auto;
}
.owner-candidate :deep(.x-button__text) {
  display: flex;
  flex: 1;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
/* 작업 결과 안내: 데이터 소스 화면의 안내 상자와 같은 모양입니다. */
.notice-box {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
}
.notice-box--success {
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-badge-success-fg);
}
.notice-box--error {
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.notice-box--warning {
  background: var(--x-color-badge-warning-bg);
  color: var(--x-color-badge-warning-fg);
}
.notice-box__icon {
  flex-shrink: 0;
  margin-top: var(--x-spacing-2xs);
}
.notice-box__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  min-width: 0;
}
.notice-box__text {
  margin: 0;
  font-weight: 600;
}
.notice-box__details {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  margin: 0;
  padding: 0;
  list-style: none;
}
.notice-box__details li {
  display: flex;
  gap: var(--x-spacing-sm);
}
.notice-box__details b {
  flex-shrink: 0;
}
.failure-box {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.link-underline:hover {
  text-decoration: underline;
}

/* 상세 정보: 2열, 768px 이상 4열 */
.info-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-md) var(--x-spacing-xl);
}
.info-grid__item {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
  min-width: 0;
}
.info-grid__owner {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.env-grid {
  display: grid;
  gap: var(--x-spacing-md);
}
.env-list {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: var(--x-spacing-sm) var(--x-spacing-xl);
}

.tab-filters {
  margin-bottom: var(--x-spacing-xs);
}
.tab-panel {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
}

/* 지표 그래프 */
.chart-legend {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-lg);
}
.chart-legend__item {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.chart-swatch {
  width: 16px;
  height: 2px;
}
.chart-swatch--total {
  background: var(--x-color-bg-primary);
}
.chart-swatch--1 {
  background: var(--q-chart-color-1);
}
.chart-swatch--3 {
  background: var(--q-chart-color-3);
}
.chart-swatch--4 {
  background: var(--q-chart-color-4);
}
.chart-swatch--5 {
  background: var(--q-chart-color-5);
}
.chart-line--total {
  stroke: var(--x-color-bg-primary);
}
.chart-line--1 {
  stroke: var(--q-chart-color-1);
}
.chart-line--3 {
  stroke: var(--q-chart-color-3);
}
.chart-line--4 {
  stroke: var(--q-chart-color-4);
}
.chart-line--5 {
  stroke: var(--q-chart-color-5);
}
.chart-line--limit,
.chart-line--error {
  stroke: var(--x-color-fg-error);
}
.chart-line--error-log {
  stroke: var(--x-color-fg-secondary);
}
.chart-refresh {
  margin-left: auto;
}
.chart-grid {
  display: grid;
  gap: var(--x-spacing-lg);
}
.chart-figure {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  margin: 0;
  padding: var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.chart-figure__caption {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.chart-figure__range {
  display: flex;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
.chart-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 112px;
}
.chart-svg {
  width: 100%;
  height: 112px;
  overflow: visible;
}

/* 5xx·오류 로그 건수 그래프: 마우스를 올린 점의 건수를 툴팁으로 보여 줍니다. */
.error-chart__caption {
  flex-wrap: wrap;
  align-items: center;
}
.error-chart__total {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.error-chart__plot {
  position: relative;
}
.error-chart__guide {
  stroke: var(--x-color-border-base);
  stroke-width: 1;
}
.error-chart__tooltip {
  top: 0;
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
}

/* 최근 오류 로그 */
.error-logs {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.error-logs__title {
  font-size: 13px;
  font-weight: 500;
}
.error-logs__list {
  max-height: 320px;
  overflow-y: auto;
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-tertiary);
}
.error-logs__time {
  margin-right: var(--x-spacing-md);
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
.error-logs__source {
  margin-right: var(--x-spacing-md);
  color: var(--x-color-fg-error);
}

/* 활용도 */
.usage-summary {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-lg);
}
.usage-chart {
  display: flex;
  gap: var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
.usage-chart__axis,
.usage-chart__legend {
  position: relative;
  flex: none;
  height: 160px;
}
.usage-chart__axis {
  width: 40px;
}
.usage-chart__legend {
  width: 64px;
}
.usage-chart__axis-label {
  position: absolute;
  right: 0;
  transform: translateY(-50%);
  white-space: nowrap;
}
.usage-chart__axis-label--start {
  right: auto;
  left: 0;
}
.usage-chart__body {
  flex: 1;
  min-width: 0;
}
.usage-chart__plot {
  position: relative;
  height: 160px;
}
.usage-chart__svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
}
.usage-chart__grid {
  stroke: var(--x-color-border-base);
}
.usage-chart__bar {
  fill: var(--x-color-bg-primary);
}
.usage-chart__bar--zero {
  fill: var(--x-color-fg-hint);
}
.usage-chart__average {
  stroke: var(--x-color-fg-secondary);
}
.usage-chart__count {
  position: absolute;
  color: var(--x-color-fg-base);
  transform: translateX(-50%);
  pointer-events: none;
}
.usage-chart__tooltip,
.error-chart__tooltip {
  position: absolute;
  z-index: 10;
  padding: var(--x-spacing-xs) var(--x-spacing-sm);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-md);
  background: var(--x-color-bg-base);
  color: var(--x-color-fg-base);
  white-space: nowrap;
  transform: translateX(-50%);
  pointer-events: none;
}
.usage-chart__ticks {
  position: relative;
  height: 20px;
  margin-top: var(--x-spacing-xs);
}
.usage-chart__ticks--tall {
  height: 36px;
}
.usage-chart__tick {
  position: absolute;
  display: flex;
  flex-direction: column;
  align-items: center;
  line-height: 1.25;
  white-space: nowrap;
  transform: translateX(-50%);
}

@media (min-width: 768px) {
  .info-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
  .env-grid,
  .chart-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (min-width: 1024px) {
  .usage-summary {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
