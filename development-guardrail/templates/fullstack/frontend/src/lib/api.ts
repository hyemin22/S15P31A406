// 백엔드 API는 같은 도메인의 /api 아래 상대 경로로만 호출합니다.
// API 주소와 키를 코드나 VITE_ 환경 변수에 넣지 않습니다.

import { reloginOnUnauthorized } from './session'

interface ApiResponse<T> {
  data: T
}

export async function apiGet<T>(path: string): Promise<T> {
  const response = await fetch(`/api${path}`, { headers: { Accept: 'application/json' } })
  // 로그인이 끝났으면 다시 로그인한 뒤 같은 화면으로 돌아옵니다.
  if (reloginOnUnauthorized(response)) return new Promise<T>(() => {})
  if (!response.ok) {
    throw new Error(`API 요청이 실패했습니다 (${response.status})`)
  }
  const body = (await response.json()) as ApiResponse<T>
  return body.data
}
