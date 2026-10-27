// 확인용 배포가 끝날 때까지 화면이 앱을 다시 읽어 오는 타이머입니다(S15P31A406-290).
// 서버는 DB에 기록한 상태만 돌려주므로 자주 읽어도 Jenkins · Argo CD를 부르지 않습니다.
// 처음에는 짧게, 상태가 그대로면 조금씩 늘려 읽고, 상태가 바뀌면 다시 짧게 읽습니다. 화면을 떠나면 멈춥니다.

import { onScopeDispose, watch } from 'vue'

export const POLL_INITIAL_MS = 3_000
export const POLL_MAX_MS = 15_000
export const POLL_BACKOFF = 1.5

/**
 * [signature]가 null이 아닌 동안(진행 중인 배포가 있는 동안) [refresh]를 되풀이해 부릅니다.
 * signature는 진행 중인 배포와 상태를 하나로 이은 문자열입니다. 값이 바뀌면 간격을 처음으로 되돌립니다.
 * [refresh]가 실패해도 화면의 마지막 값은 그대로 두고, 간격을 늘려 계속 읽습니다.
 */
export function useStatusPolling(signature: () => string | null, refresh: () => Promise<unknown>) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let delay = POLL_INITIAL_MS
  let inFlight = false
  let stopped = false

  function clear() {
    if (timer !== undefined) clearTimeout(timer)
    timer = undefined
  }

  function schedule() {
    clear()
    if (stopped || signature() === null) return
    timer = setTimeout(tick, delay)
  }

  async function tick() {
    timer = undefined
    const before = signature()
    inFlight = true
    try {
      await refresh()
    } catch {
      // 다음 차례에 다시 읽습니다.
    } finally {
      inFlight = false
    }
    if (stopped) return
    delay = signature() === before ? Math.min(delay * POLL_BACKOFF, POLL_MAX_MS) : POLL_INITIAL_MS
    schedule()
  }

  // 읽는 도중의 변화는 tick이 처리합니다. 그 밖의 변화(처음 불러옴, 취소 뒤 다시 불러옴)는 간격을 처음으로 되돌립니다.
  watch(
    signature,
    () => {
      if (inFlight) return
      delay = POLL_INITIAL_MS
      schedule()
    },
    { immediate: true },
  )

  onScopeDispose(() => {
    stopped = true
    clear()
  })
}
