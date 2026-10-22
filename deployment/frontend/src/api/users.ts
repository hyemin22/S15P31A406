import { authorizedFetch } from './http'

export type UserRole = 'DEVELOPER' | 'REVIEWER' | 'ADMIN'
export interface ManagedUser {
  userId: number
  name: string
  email: string
  employeeNo: string
  role: UserRole
  status: string
  createdAt: string
  updatedAt: string
}
export interface UserPage {
  data: ManagedUser[]
  page: number
  totalCount: number
}
export const roleLabels: Record<UserRole, string> = {
  DEVELOPER: '현업자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}
export const roleDescriptions: Record<UserRole, string> = {
  DEVELOPER: '프로젝트를 만들고 개발·공개 배포를 요청합니다.',
  REVIEWER: '공개 배포 요청을 검토하고 승인·반려합니다.',
  ADMIN: '플랫폼을 운영하고 사용자와 역할을 관리합니다.',
}
function base() {
  const url = new URL(import.meta.env.VITE_AUTH_BASE_URL)
  if (url.protocol !== 'https:' || url.username || url.password)
    throw new Error('인증 서버 설정을 확인해 주세요.')
  return `${url.origin}/api/v1/users`
}
export async function getUsers(
  keyword: string,
  role: string,
  page: number,
  size: number,
  signal?: AbortSignal,
): Promise<UserPage> {
  const query = new URLSearchParams({ keyword, page: String(page), size: String(size) })
  if (role) query.set('role', role)
  const response = await authorizedFetch(`${base()}?${query}`, { signal })
  return response.json()
}
export async function changeUserRole(userId: number, role: UserRole): Promise<ManagedUser> {
  const response = await authorizedFetch(`${base()}/${userId}/role`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ role }),
  })
  return (await response.json()).data
}
