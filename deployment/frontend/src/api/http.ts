// 플랫폼 API(/api/v1) 호출. 성공하면 { data }의 data를, 실패하면 { error }를 담은 ApiError를 던집니다.
import { getSession } from '@/auth/runtime'

const BASE_URL = '/api/v1'

/** 요청 값 검증에 실패한 필드 하나. field는 `name`, `variables[0].key`처럼 요청 본문 안의 위치입니다. */
export interface ApiFieldError {
  field: string
  reason: string
}

/**
 * 서버가 돌려준 오류. code는 ERR-APR-01 같은 오류 코드이고, message는 화면에 그대로 보여 줄 수 있습니다.
 * 요청 값 검증에 실패했으면(ERR-COMMON-01) fields에 필드마다 이유를 담습니다.
 */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly fields: ApiFieldError[] = [],
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

interface ErrorBody {
  error?: { code?: string; message?: string; fields?: ApiFieldError[] }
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
  const response = await authorizedFetch(`${BASE_URL}${path}`, { method: 'GET' })
  return (await response.json()) as Page<T>
}

export function post<T>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, withBody('POST', body))
}

export function patch<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, withBody('PATCH', body))
}

export function put<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, withBody('PUT', body))
}

/** 파일을 multipart로 보냅니다. Content-Type(경계 문자열 포함)은 브라우저가 정합니다. */
export function putForm<T>(path: string, form: FormData): Promise<T> {
  return request<T>(path, { method: 'PUT', body: form })
}

/** multipart로 파일을 POST합니다(문의 첨부 등). 큰 파일은 [timeoutMs]를 늘려 보냅니다. */
export function postForm<T>(path: string, form: FormData, timeoutMs?: number): Promise<T> {
  return request<T>(path, { method: 'POST', body: form }, timeoutMs)
}

/** 본문이 JSON이 아닌 이미지 같은 파일을 받습니다. url은 `/api/v1`부터 쓴 전체 경로입니다. */
export async function getBlob(url: string, timeoutMs?: number): Promise<Blob> {
  return (await authorizedFetch(url, { method: 'GET' }, { timeoutMs })).blob()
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

async function request<T>(path: string, init: RequestInit, timeoutMs?: number): Promise<T> {
  const response = await authorizedFetch(`${BASE_URL}${path}`, init, { timeoutMs })
  if (response.status === 204) return undefined as T
  return ((await response.json()) as { data: T }).data
}

export interface RequestObservation {
  timeoutMs?: number
  onTiming?: (timing: { authenticationMs: number; responseHeadersMs: number }) => void
}

/** 기본 12초 안에 응답이 없으면 끊습니다. 큰 파일은 observation.timeoutMs를 늘립니다. */
export async function authorizedFetch(
  url: string,
  init: RequestInit = {},
  observation: RequestObservation = {},
): Promise<Response> {
  const started = performance.now()
  const session = getSession()
  await session.ensure()
  const token = session.getAccessToken()
  if (!token) throw new ApiError(401, 'ERR-AUTH-03', '다시 로그인해 주세요.')
  const headers = new Headers(init.headers)
  headers.set('Authorization', `Bearer ${token}`)
  const authenticated = performance.now()
  const timeout = AbortSignal.timeout(observation.timeoutMs ?? 12000)
  const response = await fetch(url, {
    ...init,
    headers,
    credentials: 'omit',
    cache: 'no-store',
    signal: init.signal ? AbortSignal.any([init.signal, timeout]) : timeout,
  })
  observation.onTiming?.({
    authenticationMs: authenticated - started,
    responseHeadersMs: performance.now() - authenticated,
  })
  if (response.status === 401) session.invalidate()
  if (!response.ok) throw await toApiError(response)
  return response
}

async function toApiError(response: Response): Promise<ApiError> {
  const body = (await response.json().catch(() => ({}))) as ErrorBody
  return new ApiError(
    response.status,
    body.error?.code ?? 'ERR-UNKNOWN',
    body.error?.message ?? '요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    Array.isArray(body.error?.fields) ? body.error.fields : [],
  )
}
