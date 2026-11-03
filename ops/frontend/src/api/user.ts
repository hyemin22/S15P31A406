// 사용자 · 역할(USER-01~03, USER-06) API. 플랫폼 API 명세서의 USER가 기준입니다(docs/wiki/02-architecture/api-spec.md).
// 사용자 API는 운영 관리 백엔드가 아니라 인증 서버에 있으므로 /api 상대 경로가 아니라 인증 서버 주소로 부릅니다.
// 로그인 토큰을 받는 auth/session.ts와 같은 주소(VITE_AUTH_BASE_URL)이고, 인증 서버 CORS가 운영 관리 출처를 허용합니다.
import { request } from '@/api/client'

export type UserRole = 'DEVELOPER' | 'REVIEWER' | 'ADMIN'
export const USER_ROLES: readonly UserRole[] = ['DEVELOPER', 'REVIEWER', 'ADMIN']

/** 회원 상태. 퇴사 처리된 회원은 INACTIVE입니다. */
export type UserStatus = 'ACTIVE' | 'INACTIVE'

/** 로그인한 Entra 테넌트. 회사(CORP) 또는 개발용(DEV)입니다. */
export type IdentityProvider = 'CORP' | 'DEV'

export interface ManagedUser {
  userId: number
  name: string
  email: string
  employeeNo: string | null
  department: string | null

  role: UserRole
  status: UserStatus
  /** 회원 식별자의 테넌트로 정합니다. 옛 형식이거나 지금 켜지지 않은 테넌트면 null입니다. */
  identityProvider: IdentityProvider | null
  /** 폐기되지 않은 프로젝트를 담당할 수 있는 최대 개수. 기본 5개입니다. */
  projectLimit: number
  createdAt: string
  updatedAt: string
}

export interface UserListQuery {
  keyword: string
  role: UserRole | null
  page: number
  size: number
}

export interface UserPage {
  items: ManagedUser[]
  page: number
  totalCount: number
}

/** 인증 서버 주소가 있어야 사용자 API를 부를 수 있습니다. 로컬 npm run dev(X-Member-Id 모드)에는 없습니다. */
export function isUserApiAvailable(): boolean {
  return Boolean(import.meta.env.VITE_AUTH_BASE_URL)
}

function usersUrl(path = ''): string {
  return `${new URL(import.meta.env.VITE_AUTH_BASE_URL || '').origin}/api/v1/users${path}`
}

/** USER-01 내 정보 조회. 화면에서 본인 계정을 가리는 데 회원 ID만 씁니다. */
export async function getMyMemberId(): Promise<number> {
  const body = await request<{ data: { memberId: number } }>(usersUrl('/me'))
  return body.data.memberId
}

/** USER-02 사용자 목록 조회(관리자). 이름·이메일 검색과 역할 필터를 받습니다. */
export async function getUsers(query: UserListQuery): Promise<UserPage> {
  const params = new URLSearchParams({
    keyword: query.keyword,
    page: String(query.page),
    size: String(query.size),
  })
  if (query.role) params.set('role', query.role)
  const body = await request<{ data: ManagedUser[]; page: number; totalCount: number }>(
    usersUrl(`?${params}`),
  )
  return { items: body.data, page: body.page, totalCount: body.totalCount }
}

/** USER-03 사용자 역할 변경(관리자). 바뀐 사용자는 기존 로그인이 끝나 다시 로그인해야 합니다. */
export async function changeUserRole(userId: number, role: UserRole): Promise<ManagedUser> {
  const body = await request<{ data: ManagedUser }>(usersUrl(`/${userId}/role`), {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ role }),
  })
  return body.data
}

/** 프로젝트 상한으로 저장할 수 있는 범위(DB 제약 ck_member_project_limit과 같음). */
export const PROJECT_LIMIT_MIN = 0
export const PROJECT_LIMIT_MAX = 100

/** USER-06 사용자 프로젝트 상한 변경(관리자). 이미 담당한 프로젝트는 그대로 두고 다음 등록부터 적용합니다. */
export async function changeUserProjectLimit(
  userId: number,
  projectLimit: number,
): Promise<ManagedUser> {
  const body = await request<{ data: ManagedUser }>(usersUrl(`/${userId}/project-limit`), {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ projectLimit }),
  })
  return body.data
}
