// 첫 로딩에서 스켈레톤을 조금 늦게 보여 주는 타이머입니다(S15P31A406-307).
// 응답이 아주 빠르면 스켈레톤이 한 번 번쩍이고 사라지는 것보다 잠깐 빈 화면이 덜 어색합니다.

import { onScopeDispose, readonly, ref, watch, type WatchSource } from 'vue'

export const SKELETON_DELAY_MS = 150

/** [loading]이 [delayMs]보다 오래 이어질 때만 true가 됩니다. 로딩이 끝나면 바로 false로 돌아갑니다. */
export function useDelayedLoading(loading: WatchSource<boolean>, delayMs = SKELETON_DELAY_MS) {
  const visible = ref(false)
  let timer: ReturnType<typeof setTimeout> | undefined

  function clear() {
    if (timer !== undefined) clearTimeout(timer)
    timer = undefined
  }

  watch(
    loading,
    (value) => {
      clear()
      if (!value || delayMs <= 0) {
        visible.value = value
        return
      }
      timer = setTimeout(() => {
        timer = undefined
        visible.value = true
      }, delayMs)
    },
    { immediate: true },
  )

  onScopeDispose(clear)
  return readonly(visible)
}
