// 역할 이름. 앱 주소의 플랫폼 머리말(src/app-shell)도 쓰므로 API 호출 모듈과 따로 둡니다.
export type UserRole = 'DEVELOPER' | 'REVIEWER' | 'ADMIN'
export const roleLabels: Record<UserRole, string> = {
  DEVELOPER: '현업자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}
