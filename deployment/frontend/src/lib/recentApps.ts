import { readonly, ref } from 'vue'
import type { AppEnvironment } from './appFrame'

/** 브라우저에 기억하는 최근 방문 앱 수. 넘으면 가장 먼저 들어온 것부터 지웁니다. */
export const RECENT_APP_LIMIT = 5

/** 사이드바 「최근 방문」의 한 줄. 앱 보기(/apps/:id/view)를 열 때 기록합니다. */
export interface RecentApp {
  projectId: number
  name: string
  environment: AppEnvironment
  /** 방문한 시각(ms) */
  visitedAt: number
}

// 서버에 저장하지 않고 이 브라우저의 localStorage에만 둡니다. 키에 회원 ID를 넣어 같은 브라우저의 다른 계정과 섞이지 않게 하고,
// 로그아웃해도 지우지 않아 다시 로그인하면 이어서 보입니다(앱 이름과 ID만 담고 토큰 · 주소는 담지 않습니다).
const KEY_PREFIX = 'gscode:recent-apps:v1:'
const recent = ref<RecentApp[]>([])
let owner: string | null = null

function storageKey(memberId: string) {
  return KEY_PREFIX + memberId
}

function isRecentApp(value: unknown): value is RecentApp {
  if (typeof value !== 'object' || value === null) return false
  const item = value as Record<string, unknown>
  return (
    typeof item.projectId === 'number' &&
    Number.isSafeInteger(item.projectId) &&
    item.projectId > 0 &&
    typeof item.name === 'string' &&
    item.name.trim() !== '' &&
    (item.environment === 'live' || item.environment === 'preview') &&
    typeof item.visitedAt === 'number' &&
    Number.isFinite(item.visitedAt)
  )
}

/** 저장값을 읽습니다. 깨진 값은 조용히 버리고, 형식이 틀린 항목 · 중복 · 한도를 넘는 항목은 빼서 다시 저장합니다. */
function read(memberId: string): RecentApp[] {
  const key = storageKey(memberId)
  try {
    const raw = localStorage.getItem(key)
    if (raw === null) return []
    const parsed: unknown = JSON.parse(raw)
    const seen = new Set<string>()
    const items = (Array.isArray(parsed) ? parsed : [])
      .filter(isRecentApp)
      .filter((item) => {
        const id = `${item.projectId}:${item.environment}`
        if (seen.has(id)) return false
        seen.add(id)
        return true
      })
      .slice(0, RECENT_APP_LIMIT)
      .map(({ projectId, name, environment, visitedAt }) => ({
        projectId,
        name,
        environment,
        visitedAt,
      }))
    if (!Array.isArray(parsed) || items.length !== parsed.length) write(memberId, items)
    return items
  } catch {
    try {
      localStorage.removeItem(key)
    } catch {
      /* 저장소를 쓸 수 없으면 기록 없이 둡니다. */
    }
    return []
  }
}

function write(memberId: string, items: RecentApp[]) {
  try {
    if (items.length) localStorage.setItem(storageKey(memberId), JSON.stringify(items))
    else localStorage.removeItem(storageKey(memberId))
  } catch {
    /* 저장소가 막혀도(사생활 보호 모드, 용량 초과) 이 화면에서는 목록을 계속 보여 줍니다. */
  }
}

/** [memberId]의 기록을 읽어 사이드바 목록을 바꿉니다. 로그인한 사람이 바뀌거나 다른 탭이 기록을 바꿨을 때 부릅니다. */
function loadRecentApps(memberId: string | null | undefined) {
  owner = memberId ?? null
  recent.value = owner ? read(owner) : []
}

/** 앱 보기를 열었다고 기록합니다. 같은 앱(같은 환경)은 맨 앞으로 옮기고, 5개를 넘으면 가장 오래된 것을 지웁니다. */
function recordVisit(memberId: string, app: Omit<RecentApp, 'visitedAt'>) {
  if (owner !== memberId) loadRecentApps(memberId)
  const items = [
    { ...app, visitedAt: Date.now() },
    ...read(memberId).filter(
      (item) => !(item.projectId === app.projectId && item.environment === app.environment),
    ),
  ].slice(0, RECENT_APP_LIMIT)
  write(memberId, items)
  recent.value = items
}

/** 더 이상 열 수 없는 앱(중지 · 폐기, 권한 없음)을 기록에서 뺍니다. */
function forgetVisit(memberId: string, projectId: number, environment: AppEnvironment) {
  const items = read(memberId).filter(
    (item) => !(item.projectId === projectId && item.environment === environment),
  )
  write(memberId, items)
  if (owner === memberId) recent.value = items
}

/** 다른 탭에서 기록이 바뀌면 이 탭의 사이드바도 맞춥니다. */
function onStorage(event: StorageEvent) {
  if (owner && (event.key === null || event.key === storageKey(owner))) recent.value = read(owner)
}

/** 사이드바 「최근 방문」과 앱 보기 화면이 함께 쓰는 최근 방문 기록 */
export function useRecentApps() {
  return {
    recentApps: readonly(recent),
    loadRecentApps,
    recordVisit,
    forgetVisit,
    onStorage,
  }
}
