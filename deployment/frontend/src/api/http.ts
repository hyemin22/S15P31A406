// 플랫폼 API(/api/v1) 호출. 성공하면 { data }의 data를, 실패하면 { error }를 담은 ApiError를 던집니다.
// 로그인(플랫폼 토큰을 Bearer로 붙이기)은 프론트 로그인 작업에서 여기에 더합니다.

const BASE_URL = '/api/v1'

/** 서버가 돌려준 오류. code는 ERR-APR-01 같은 오류 코드이고, message는 화면에 그대로 보여 줄 수 있습니다. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

interface ErrorBody {
  error?: { code?: string; message?: string }
}

export function get<T>(path: string): Promise<T> {
  return request<T>(path, { method: 'GET' })
}

/** 페이징 목록 응답. page는 1부터 시작합니다. */
export interface Page<T> {
  data: T[]
  page: number
  totalCount: number
}

/** 페이징 목록은 data 말고도 page와 totalCount를 최상위에 담으므로 본문 전체를 돌려줍니다. */
export async function getPage<T>(path: string): Promise<Page<T>> {
  const response = await fetch(`${BASE_URL}${path}`, { method: 'GET' })
  if (!response.ok) {
    throw await toApiError(response)
  }
  return (await response.json()) as Page<T>
}

export function post<T>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, withBody('POST', body))
}

export function put<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, withBody('PUT', body))
}

/** 삭제는 본문 없이 204로 응답합니다. */
export function del(path: string): Promise<void> {
  return request<void>(path, { method: 'DELETE' })
}

function withBody(method: string, body: unknown): RequestInit {
  return {
    method,
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  }
}

async function request<T>(path: string, init: RequestInit): Promise<T> {
  const response = await fetch(`${BASE_URL}${path}`, init)
  if (!response.ok) {
    throw await toApiError(response)
  }
  if (response.status === 204) {
    return undefined as T
  }
  return ((await response.json()) as { data: T }).data
}

async function toApiError(response: Response): Promise<ApiError> {
  const body = (await response.json().catch(() => ({}))) as ErrorBody
  return new ApiError(
    response.status,
    body.error?.code ?? 'ERR-UNKNOWN',
    body.error?.message ?? '요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
  )
}
