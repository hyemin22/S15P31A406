// 탭이 보일 때만 되풀이해 부르는 타이머입니다(S15P31A406-602, 배포 포털 src/lib/useVisiblePolling.ts와 같음). 헤더의 읽지 않은 알림 수처럼 화면을 보는 동안만 새로 고치면 되는 값에 씁니다.
// 숨긴 탭에서는 타이머를 멈춰 서버를 부르지 않고, 탭이 다시 보이면 바로 한 번 부른 뒤 간격을 새로 셉니다.

import { onMounted, onScopeDispose } from 'vue'

/** 탭이 보이는 동안 [run]을 [intervalMs]마다 부릅니다. 컴포넌트가 사라지면 멈춥니다. 처음 한 번은 부르는 쪽이 직접 부릅니다. */
export function useVisiblePolling(run: () => void, intervalMs: number) {
  let timer: ReturnType<typeof setInterval> | undefined

  function stop() {
    if (timer !== undefined) clearInterval(timer)
    timer = undefined
  }

  function start() {
    stop()
    if (document.visibilityState === 'visible') timer = setInterval(run, intervalMs)
  }

  function onVisibilityChange() {
    if (document.visibilityState === 'visible') run()
    start()
  }

  onMounted(() => {
    start()
    document.addEventListener('visibilitychange', onVisibilityChange)
  })
  onScopeDispose(() => {
    stop()
    document.removeEventListener('visibilitychange', onVisibilityChange)
  })
}
