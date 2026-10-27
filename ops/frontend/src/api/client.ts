// API 호출 공통 처리. HTTP 클라이언트 라이브러리 없이 fetch를 감싸 씁니다(docs/conventions/api.md).
// 오류 응답 `{ error: { code, message, traceId, fields } }`을 ApiError 하나로 바꿔서 던집니다.

import { getSession, LoginRequiredError } from '@/auth/session'

export interface ApiFieldError {
  field: string
  reason: string
}

/** API 오류. 화면은 status와 code로 분기하고, message 문구로 분기하지 않습니다. */
export class ApiError extends Error {
  readonly status: number
  readonly code: string | null
  readonly traceId: string | null
  readonly fields: ApiFieldError[]

  constructor(
    status: number,
    code: string | null,
    message: string,
    traceId: string | null = null,
    fields: ApiFieldError[] = [],
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.traceId = traceId
    this.fields = fields
  }
}

/** 응답이 없을 때(네트워크 오류)의 상태 값. 화면은 502와 같이 안내합니다. */
export const NETWORK_ERROR_STATUS = 0

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

function stringOrNull(value: unknown): string | null {
  return typeof value === 'string' ? value : null
}

function toFieldErrors(value: unknown): ApiFieldError[] {
  if (!Array.isArray(value)) return []
  return value.flatMap((item) =>
    isRecord(item) && typeof item.field === 'string' && typeof item.reason === 'string'
      ? [{ field: item.field, reason: item.reason }]
      : [],
  )
}

async function toApiError(response: Response): Promise<ApiError> {
  const body: unknown = await response.json().catch(() => null)
  const error = isRecord(body) && isRecord(body.error) ? body.error : null
  return new ApiError(
    response.status,
    stringOrNull(error?.code),
    stringOrNull(error?.message) ?? '요청을 처리하지 못했습니다.',
    stringOrNull(error?.traceId),
    toFieldErrors(error?.fields),
  )
}

// 로그인을 확인하는 환경이면 플랫폼 액세스 JWT를 붙입니다. 로그인하지 않았으면 로그인 화면으로 보냅니다(api.md §3의 401).
async function authorization(): Promise<Record<string, string>> {
  const session = getSession()
  if (!session.loginRequired) return {}
  try {
    return { Authorization: `Bearer ${await session.accessToken()}` }
  } catch (cause) {
    if (!(cause instanceof LoginRequiredError)) {
      throw new ApiError(NETWORK_ERROR_STATUS, null, '인증 서버에 연결하지 못했습니다.')
    }
    session.redirectToLogin()
    throw new ApiError(401, null, '로그인이 필요합니다.')
  }
}

async function send(path: string, init: RequestInit): Promise<Response> {
  const credentials = await authorization()
  let response: Response
  try {
    response = await fetch(path, {
      ...init,
      headers: { Accept: 'application/json', ...credentials, ...init.headers },
    })
  } catch {
    throw new ApiError(NETWORK_ERROR_STATUS, null, '서버에 연결하지 못했습니다.')
  }
  if (response.status === 401 && getSession().loginRequired) getSession().redirectToLogin()
  if (!response.ok) throw await toApiError(response)
  return response
}

/** `/api/v1`로 시작하는 상대 경로로 요청하고 JSON 본문을 돌려줍니다. 응답 모양은 호출하는 쪽의 타입을 믿습니다. */
export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await send(path, init)
  return response.json()
}

/** 본문이 없는 응답(204)을 주는 API를 부릅니다. */
export async function requestNoContent(path: string, init: RequestInit = {}): Promise<void> {
  await send(path, init)
}

/** api.md §3의 상태 코드별 안내 문구. 404 문구는 대상에 따라 다르므로 호출하는 쪽이 정합니다. */
export function errorMessage(error: unknown, notFound = '대상을 찾을 수 없습니다.'): string {
  if (!(error instanceof ApiError)) return '알 수 없는 오류가 발생했습니다.'
  if (error.status === 401) return '로그인이 필요합니다.'
  if (error.status === 403) return '권한이 없습니다.'
  if (error.status === 404) return notFound
  if (error.status === 501) return '준비 중인 기능입니다.'
  if (error.status === NETWORK_ERROR_STATUS || error.status >= 500) {
    const trace = error.traceId ? ` (문의 코드: ${error.traceId})` : ''
    return `잠시 후 다시 시도해 주세요.${trace}`
  }
  return error.message
}
