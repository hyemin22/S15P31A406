// 여러 화면(운영 현황, 서비스 상세)이 함께 쓰는 앱 타입·상태·헬스·작업 라벨입니다.
// 정리 단계는 화면에서 중단(서버 다운, `STOPPED`)·비활성(백업 후 데이터 삭제, `DISPOSED`)이라고 부릅니다(S15P31A406-364).
import type { AppType, Operation } from '@/api/lifecycle'
import type { AppStatus, Health } from '@/api/service'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

/**
 * 앱 타입(API 명세서 `AppType`) 이름. 화면은 서버가 있는지로 정적 앱·풀스택 앱 둘로만 나눕니다(S15P31A406-524).
 * DB를 쓰는지는 데이터 소스·앱 DB로 따로 정해져 분류에 넣지 않고, 지난 값(`FE_ONLY`·`FE_BE_DB`)도 같은 이름으로 보여 줍니다.
 */
export const TYPE_LABEL: Record<AppType, string> = {
  STATIC_WEBSITE: '정적 앱',
  FE_ONLY: '정적 앱',
  FE_BE: '풀스택 앱',
  FE_BE_DB: '풀스택 앱',
}

/** 앱 타입 필터의 선택지와, 고르면 함께 거르는 앱 타입. 지난 값도 같은 분류로 걸립니다. */
export const TYPE_FILTER: Record<'STATIC_WEBSITE' | 'FE_BE', AppType[]> = {
  STATIC_WEBSITE: ['STATIC_WEBSITE', 'FE_ONLY'],
  FE_BE: ['FE_BE', 'FE_BE_DB'],
}

/** 저장 상태(API 명세서 `AppStatus`) 배지. `ARCHIVED`는 정리 2단계 전에 보관된 앱으로, 지금은 중단과 같이 다뤄 「중단」으로 보여 줍니다. */
export const STATUS_INFO: Record<AppStatus, { label: string; tone: StatusTone }> = {
  DEVELOPING: { label: '개발 중', tone: 'info' },
  OPERATING: { label: '운영 중', tone: 'success' },
  STOPPED: { label: '중단', tone: 'disabled' },
  ARCHIVED: { label: '중단', tone: 'disabled' },
  DISPOSED: { label: '삭제', tone: 'disabled' },
}

/** 헬스(API 명세서 `Health`) 배지 */
export const HEALTH_INFO: Record<Health, { label: string; tone: StatusTone }> = {
  HEALTHY: { label: '정상', tone: 'success' },
  UNHEALTHY: { label: '장애', tone: 'danger' },
  STARTING: { label: '기동 중', tone: 'info' },
  UNKNOWN: { label: '확인 불가', tone: 'challenge' },
  NOT_APPLICABLE: { label: '해당 없음', tone: 'disabled' },
}

/** 비동기 작업(API 명세서 `Operation`) 이름. `ARCHIVE`는 지난 기록에만 있습니다. */
export const OPERATION_LABEL: Record<Operation, string> = {
  STOP: '중단',
  RESTART: '복구',
  ARCHIVE: '보관',
  RESTORE: '백업 복구',
  DISPOSE: '삭제',
}
