import { readonly, ref } from 'vue'
import { getNotifications } from '@/api/notification'

// 헤더 알림 배지의 읽지 않은 알림 수. 헤더와 알림 화면이 같은 값을 보도록 모듈에 하나만 둡니다.
// 서버 값의 사본이 아니라 "마지막으로 센 수"이고, 화면이 바뀔 때와 30초마다 다시 셉니다.
const unreadCount = ref<number | null>(null)
const failed = ref(false)

/** 읽지 않은 알림 수를 서버에서 다시 셉니다. 실패하면 수를 비우고 failed를 켭니다. */
async function refreshUnreadCount(): Promise<void> {
  try {
    const page = await getNotifications({ unreadOnly: true, page: 1, size: 1 })
    unreadCount.value = page.unreadCount
    failed.value = false
  } catch {
    unreadCount.value = null
    failed.value = true
  }
}

/** 헤더 알림 배지와 알림 화면이 함께 쓰는 읽지 않은 알림 수 */
export function useUnreadNotificationCount() {
  return {
    unreadCount: readonly(unreadCount),
    failed: readonly(failed),
    refreshUnreadCount,
  }
}
