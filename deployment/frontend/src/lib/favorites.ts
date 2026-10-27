import { reactive, readonly, ref } from 'vue'
import { addFavorite, listFavorites, removeFavorite, type FavoriteProject } from '@/api/favorite'
import { ApiError } from '@/api/http'

/** 사이드바에 펼쳐 보이는 즐겨찾기 수. 넘으면 「전체 보기」 창에서 찾습니다. */
export const SIDEBAR_FAVORITE_LIMIT = 5

// 사이드바 즐겨찾기와 앱 스토어 · 앱 상세 · 앱 보기의 별표가 같은 값을 보도록 모듈에 하나만 둡니다(unreadNotifications와 같은 방식).
const top = ref<FavoriteProject[]>([])
const totalCount = ref(0)
const loading = ref(false)
const failed = ref(false)
/** 이 화면에서 별표로 바꾼 앱의 즐겨찾기 여부. 서버가 준 처음 값(PROJ-01 · 02 `favorite`)보다 앞섭니다. */
const toggled = reactive(new Map<number, boolean>())
/** 저장 중인 앱. 같은 앱을 연달아 눌러 요청이 엇갈리지 않게 저장이 끝날 때까지 별표를 막습니다. */
const pending = reactive(new Set<number>())
let generation = 0

/** 사이드바에 보일 즐겨찾기(조회수 순 앞 5개)와 전체 개수를 다시 받습니다. 실패하면 이전 목록을 두고 failed를 켭니다. */
async function refreshFavorites(): Promise<void> {
  const version = ++generation
  loading.value = true
  try {
    const page = await listFavorites({ page: 1, size: SIDEBAR_FAVORITE_LIMIT })
    if (version !== generation) return
    top.value = page.data
    totalCount.value = page.totalCount
    failed.value = false
  } catch {
    if (version === generation) failed.value = true
  } finally {
    if (version === generation) loading.value = false
  }
}

function isFavorite(projectId: number, initial: boolean): boolean {
  return toggled.get(projectId) ?? initial
}

/**
 * 별표를 누르면 먼저 화면을 바꾸고(낙관적 갱신) 서버에 저장합니다. 실패하면 이전 값으로 되돌리고 화면에 보여 줄 이유를 돌려줍니다.
 * 성공하면 사이드바 목록을 다시 받습니다(조회수 순이라 화면에서 끼워 넣지 않음).
 */
async function setFavorite(
  projectId: number,
  next: boolean,
  initial: boolean,
): Promise<string | null> {
  if (pending.has(projectId)) return null
  const previous = isFavorite(projectId, initial)
  toggled.set(projectId, next)
  pending.add(projectId)
  try {
    await (next ? addFavorite(projectId) : removeFavorite(projectId))
    void refreshFavorites()
    return null
  } catch (error) {
    toggled.set(projectId, previous)
    return error instanceof ApiError
      ? error.message
      : '즐겨찾기를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.'
  } finally {
    pending.delete(projectId)
  }
}

let owner: string | null = null

/** 로그인한 사람을 알려 줍니다. 다른 사람으로 다시 로그인하면 앞사람의 별표 상태와 목록을 비웁니다. */
function setFavoriteOwner(memberId: string | null) {
  if (memberId === owner) return
  owner = memberId
  generation++
  toggled.clear()
  pending.clear()
  top.value = []
  totalCount.value = 0
  failed.value = false
  loading.value = false
}

/** 사이드바와 별표 버튼이 함께 쓰는 즐겨찾기 상태 */
export function useFavorites() {
  return {
    favorites: readonly(top),
    totalCount: readonly(totalCount),
    loading: readonly(loading),
    failed: readonly(failed),
    pending: readonly(pending),
    refreshFavorites,
    isFavorite,
    setFavorite,
    setFavoriteOwner,
  }
}
