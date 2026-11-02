/** 이전 회원은 사번·부서가 없을 수 있으므로 있는 정보만 표시합니다. */
export function memberLabel(member: {
  name: string
  employeeNo?: string | null
  department?: string | null
}): string {
  const name = member.employeeNo ? `${member.name}(${member.employeeNo})` : member.name
  return member.department ? `${name} / ${member.department}` : name
}
