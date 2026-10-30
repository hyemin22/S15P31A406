// 회원(OPS-13) API. 운영 관리 API 명세서의 "회원 검색"이 기준입니다.
import { request } from '@/api/client'

/** 회원 검색 결과 한 명. 퇴사자는 나오지 않습니다. */
export interface MemberSearchItem {
  memberId: number
  name: string
  email: string
  employeeNo: string | null
  department: string | null
}

/** OPS-13 회원 검색(관리자). 이름·사번·부서·이메일의 일부로 찾고, 이름순 최대 20명을 돌려줍니다. */
export async function searchMembers(keyword: string): Promise<MemberSearchItem[]> {
  const params = new URLSearchParams({ keyword })
  const body = await request<{ data: MemberSearchItem[] }>(`/api/v1/admin/members?${params}`)
  return body.data
}
