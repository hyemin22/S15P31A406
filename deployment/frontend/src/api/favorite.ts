// 앱 즐겨찾기(FAV-01 목록, FAV-02 추가, FAV-03 해제) API. 로그인한 사람 자신의 즐겨찾기만 다룹니다.
// 운영 중인 앱만 더할 수 있고 목록도 운영 중인 앱만 보여 줍니다. 추가 · 해제는 여러 번 불러도 결과가 같습니다(204).

import type { AppCategory } from './project'
import { del, getPage, put, type Page } from './http'

/** FAV-01 즐겨찾기 목록의 한 줄 */
export interface FavoriteProject {
  projectId: number
  name: string
  domain: string
  category: AppCategory
  serviceUrl: string
  /** 운영 환경의 최근 30일(오늘 포함) 일별 접속 수. 같은 사람이 하루에 여러 번 열어도 1입니다. */
  viewCount: number
  favoritedAt: string
}

export interface FavoriteListQuery {
  keyword?: string
  page?: number
  size?: number
}

/** FAV-01 내 즐겨찾기 목록. 조회수가 많은 순, 같으면 이름순입니다. 검색어는 이름 · 도메인에서 찾습니다. */
export function listFavorites(query: FavoriteListQuery = {}): Promise<Page<FavoriteProject>> {
  const params = new URLSearchParams()
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim())
  if (query.page) params.set('page', String(query.page))
  if (query.size) params.set('size', String(query.size))
  const search = params.toString()
  return getPage<FavoriteProject>(`/favorites${search ? `?${search}` : ''}`)
}

/** FAV-02 즐겨찾기 추가(204). 운영 중이 아닌 앱이면 ERR-FAV-01(409)입니다. */
export function addFavorite(projectId: number): Promise<void> {
  return put<void>(`/favorites/${projectId}`, undefined)
}

/** FAV-03 즐겨찾기 해제(204). 즐겨찾기하지 않은 앱이어도 성공합니다. */
export function removeFavorite(projectId: number): Promise<void> {
  return del(`/favorites/${projectId}`)
}
