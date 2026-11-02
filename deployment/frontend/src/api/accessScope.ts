// 공개 범위 API. 공개 요청(DEP-02)에서 운영 주소를 열 수 있는 부서·사용자를 고를 때 부릅니다.
// 직원 정보를 모으지 못하도록 부서는 이름만, 사용자는 이름과 사번이 모두 맞는 한 명만 받습니다(S15P31A406-428).

import { get } from './http'

/** 공개 범위를 고를 수 있는 부서 하나. 활동 중인 회원의 부서만 옵니다. */
export interface AccessScopeDepartment {
  department: string
}

/** 공개 범위를 고를 수 있는 사용자 하나(활동 중인 회원). 이메일·사번은 오지 않습니다. */
export interface AccessScopeMember {
  memberId: number
  name: string
  department: string | null
}

/** 이름·사번으로 확인한 결과. 찾지 못하면 found가 false이고 member는 null입니다. */
export interface MemberLookupResult {
  found: boolean
  member: AccessScopeMember | null
}

/**
 * DEP-02 본문의 공개 범위. 셋 중 하나 이상은 골라야 합니다.
 * 승인자·관리자·담당 현업자는 공개 범위와 상관없이 늘 열 수 있고, 확인용 주소에는 적용하지 않습니다.
 */
export interface AccessScopeRequest {
  companyWide: boolean
  departments: string[]
  memberIds: number[]
}

/** 공개 요청 응답(DEP-02, DEP-14, APR-02)의 공개 범위. 부서·사용자는 이름순입니다. */
export interface AccessScope {
  companyWide: boolean
  departments: string[]
  members: { memberId: number; name: string; department: string | null }[]
}

/** 공개 범위로 고를 수 있는 부서(이름순) */
export function listDepartments(): Promise<AccessScopeDepartment[]> {
  return get<AccessScopeDepartment[]>('/access-scope/departments')
}

/**
 * 이름과 사번이 모두 정확히 맞는 활동 중인 사용자를 확인합니다(SCOPE-02).
 * 같은 사용자는 1분에 10번까지 부를 수 있고, 넘으면 ERR-SCOPE-01(429)입니다.
 */
export function findMember(name: string, employeeNo: string): Promise<MemberLookupResult> {
  const query = new URLSearchParams({ name: name.trim(), employeeNo: employeeNo.trim() })
  return get<MemberLookupResult>(`/access-scope/member?${query.toString()}`)
}

/** 사용자 이름 뒤에 부서를 괄호로 붙입니다. 부서가 없으면 이름만 씁니다. */
export function memberLabel(member: { name: string; department: string | null }): string {
  return member.department ? `${member.name}(${member.department})` : member.name
}

/**
 * 공개 범위를 읽기 전용으로 보여 줄 줄들. 공개 범위가 없는 지난 요청과 부서·사용자 없이 사내 전체인 요청은
 * 「사내 전체」 한 줄입니다.
 */
export function accessScopeLines(scope: AccessScope | null | undefined): string[] {
  if (!scope || (scope.departments.length === 0 && scope.members.length === 0)) {
    return ['사내 전체']
  }
  const lines: string[] = []
  if (scope.companyWide) {
    lines.push('사내 전체')
  }
  if (scope.departments.length > 0) {
    lines.push(`부서: ${scope.departments.join(', ')}`)
  }
  if (scope.members.length > 0) {
    lines.push(`사용자: ${scope.members.map(memberLabel).join(', ')}`)
  }
  return lines
}
