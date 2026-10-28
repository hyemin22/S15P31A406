// 앱 환경 변수(ENV-01 조회, ENV-02 한꺼번에 바꾸기) API. 담당 현업자는 바꾸고, 관리자는 보기만 합니다.
// 값은 빌드가 아니라 앱이 시작할 때 넣으므로, 저장하면 실행 중인 확인용 · 공개 앱이 새 값으로 다시 시작합니다.
// 비밀정보 값은 저장만 하고 다시 돌려주지 않습니다(value가 늘 null). MCP용 ENV-03 · ENV-04는 포털에서 쓰지 않습니다.
// 화면만 있는 앱(STATIC_WEBSITE)은 쓸 수 없어 ERR-ENV-01(409), 서버에 저장소가 없으면 ERR-ENV-04(503)입니다.

import { get, patch } from './http'

/** 앱이 실행 중인 곳. DEV는 확인용 주소, PROD는 공개 주소입니다. */
export type AppEnvRuntime = 'DEV' | 'PROD'

/** 환경 변수 하나. 비밀정보(secret)면 value가 늘 null입니다. */
export interface AppEnvVariable {
  key: string
  value: string | null
  secret: boolean
  updatedAt: string | null
}

/** ENV-01 · ENV-02 응답. variables는 이름순입니다. */
export interface AppEnv {
  projectId: number
  variables: AppEnvVariable[]
  /** 저장하면 다시 시작하는 실행 중인 앱. 비었으면 다음 확인용 배포부터 적용됩니다. */
  runningEnvs: AppEnvRuntime[]
  maxVariables: number
  /** 값 하나의 최대 크기(UTF-8 바이트) */
  maxValueBytes: number
}

/** ENV-02 바꿀 항목 하나. 추가 · 수정은 value가 필요하고, delete: true면 그 이름을 지웁니다. */
export type AppEnvChange =
  { key: string; value: string; secret: boolean } | { key: string; delete: true }

/** 비밀정보 값 대신 보여 주는 글자 */
export const SECRET_MASK = '••••••••'

/** ENV-01 앱 환경 변수 목록 */
export function getAppEnv(projectId: number): Promise<AppEnv> {
  return get<AppEnv>(`/projects/${projectId}/env`)
}

/** ENV-02 여러 항목을 한 번에 추가 · 수정 · 삭제합니다. 바뀐 뒤의 전체 목록을 돌려줍니다. 담당 현업자만 됩니다. */
export function updateAppEnv(projectId: number, variables: AppEnvChange[]): Promise<AppEnv> {
  return patch<AppEnv>(`/projects/${projectId}/env`, { variables })
}
