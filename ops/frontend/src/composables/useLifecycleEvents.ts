import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { errorMessage } from '@/api/client'
import { getLifecycleEvents, type LifecycleEvent } from '@/api/lifecycle'

const HISTORY_SIZE = 20
const POLL_INTERVAL_MS = 5000

/**
 * 앱의 처리 이력(OPS-11)을 불러오고, 작업이 진행 중이면 끝날 때까지 5초마다 다시 불러옵니다.
 * 진행 여부는 원래 상세(OPS-10)의 currentOperation으로 보지만(api.md §4), OPS-10이 생기기 전까지는
 * 가장 최근 기록이 `*_STARTED`인지로 판단합니다.
 */
export function useLifecycleEvents(projectId: Readonly<Ref<number | null>>) {
  const events = ref<LifecycleEvent[]>([])
  const error = ref<string | null>(null)
  const loading = ref(false)
  const inProgress = computed(() => events.value[0]?.type.endsWith('_STARTED') ?? false)
  let timer: ReturnType<typeof setTimeout> | undefined
  let disposed = false
  // 앱을 바꾸는 사이 늦게 온 이전 앱의 응답이 화면을 덮지 않게 마지막 요청만 반영합니다.
  let requestSeq = 0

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
      events.value = page.items
      error.value = null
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

  return { events, error, loading, inProgress, reload }
}
