import { readonly, ref } from 'vue'
import { getNotifications } from '@/api/notification'

// 헤더 알림 버튼의 읽지 않은 알림 수. 헤더와 알림 화면이 같은 값을 보도록 모듈에 하나만 둡니다.
// 운영 관리 백엔드가 응답하지 않으면(운영 관리 백엔드를 띄우지 않은 환경 등) available을 끄고 헤더는 알림 버튼을 숨깁니다.
const unreadCount = ref(0)
const available = ref(false)

/** 읽지 않은 알림 수를 서버에서 다시 셉니다. 실패하면 조용히 알림 버튼을 숨깁니다. */
async function refreshUnreadCount(): Promise<void> {
  try {
    const page = await getNotifications({ unreadOnly: true, page: 1, size: 1 })
    unreadCount.value = page.unreadCount
    available.value = true
  } catch {
    unreadCount.value = 0
    available.value = false
  }
}

/** 헤더 알림 버튼과 알림 화면이 함께 쓰는 읽지 않은 알림 수 */
export function useUnreadNotifications() {
  return {
    unreadCount: readonly(unreadCount),
    available: readonly(available),
    refreshUnreadCount,
  }
}
