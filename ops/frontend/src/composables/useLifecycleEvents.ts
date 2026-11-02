import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { errorMessage } from '@/api/client'
import { getLifecycleEvents, type LifecycleEvent, type LifecycleEventType } from '@/api/lifecycle'

const HISTORY_SIZE = 20
const POLL_INTERVAL_MS = 5000

/** 작업(중지·재시작·보관·복구·폐기)이 아닌 기록. 작업 도중에도 남을 수 있어 진행 여부 판단에서 뺍니다. */
const NON_OPERATION_TYPES: LifecycleEventType[] = [
  'BACKUP_DELETED',
  'EXECUTION_RESUMED',
  'EXECUTION_STOPPED',
  'OWNER_NOTIFIED',
  'ADMIN_NOTIFIED',
  'EXTENDED',
  'OWNER_CHANGED',
  'DISPOSE_NOTIFIED',
  // 삭제 작업이 끝나면 DISPOSED 바로 뒤에 남는 최종 정리 기록입니다.
  'PURGED',
]

/**
 * 앱의 처리 이력(OPS-11)을 불러오고, 작업이 진행 중이면 끝날 때까지 5초마다 다시 불러옵니다.
 * 진행 여부는 가장 최근의 작업 기록이 `*_STARTED`인지로 판단합니다. 담당 변경처럼 작업 도중에 남을 수 있는 기록은 빼고 봅니다.
 * 처리 이력 화면(비활성 서비스)에는 상세(OPS-10)가 없어 같은 방식을 함께 씁니다.
 *
 * 작업이 끝났는지는 [onFinished]로 받습니다. 다른 앱으로 바꿀 때 이력을 비우면서 진행 중이 아니게 되는 것은 끝난 것으로 보지 않습니다.
 */
export function useLifecycleEvents(projectId: Readonly<Ref<number | null>>) {
  const events = ref<LifecycleEvent[]>([])
  const error = ref<string | null>(null)
  const loading = ref(false)
  /** 가장 최근의 작업 기록(시작·성공·실패). 작업이 끝났으면 결과 기록입니다. */
  const latestOperationEvent = computed(() =>
    events.value.find((event) => !NON_OPERATION_TYPES.includes(event.type)),
  )
  const inProgress = computed(() => latestOperationEvent.value?.type.endsWith('_STARTED') ?? false)
  let timer: ReturnType<typeof setTimeout> | undefined
  let disposed = false
  // 앱을 바꾸는 사이 늦게 온 이전 앱의 응답이 화면을 덮지 않게 마지막 요청만 반영합니다.
  let requestSeq = 0
  /** 지금 이력이 어느 앱의 것인지. 앱을 바꾸면 비웁니다. */
  let loadedFor: number | null = null
  const finishedHandlers: Array<() => void> = []

  async function reload(): Promise<void> {
    clearTimeout(timer)
    const id = projectId.value
    const seq = ++requestSeq
    if (id === null) {
      loading.value = false
      return
    }
    loading.value = true
    try {
      const page = await getLifecycleEvents({ projectId: id, page: 1, size: HISTORY_SIZE })
      if (seq !== requestSeq) return
      const wasInProgress = loadedFor === id && inProgress.value
      events.value = page.items
      loadedFor = id
      error.value = null
      if (wasInProgress && !inProgress.value) finishedHandlers.forEach((handler) => handler())
    } catch (e) {
      if (seq !== requestSeq) return
      error.value = errorMessage(e, '앱을 찾을 수 없습니다.')
    } finally {
      if (seq === requestSeq) loading.value = false
    }
    // 화면을 떠난 뒤 도착한 응답이 폴링을 다시 시작하지 않게 합니다.
    if (!disposed && seq === requestSeq && inProgress.value) {
      timer = setTimeout(reload, POLL_INTERVAL_MS)
    }
  }

  // 다른 앱으로 바뀌면 이전 앱의 이력·오류를 먼저 지웁니다.
  watch(
    projectId,
    () => {
      events.value = []
      loadedFor = null
      error.value = null
      return reload()
    },
    { immediate: true },
  )
  onScopeDispose(() => {
    disposed = true
    requestSeq++
    clearTimeout(timer)
  })

  /** 같은 앱에서 진행 중이던 작업이 끝나(결과 기록이 생겨) 이력을 다시 받았을 때 부를 함수를 등록합니다. */
  function onFinished(handler: () => void) {
    finishedHandlers.push(handler)
  }

  return { events, error, loading, inProgress, latestOperationEvent, reload, onFinished }
}
