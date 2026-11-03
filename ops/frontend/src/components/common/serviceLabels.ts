// 여러 화면(운영 현황, 서비스 상세)이 함께 쓰는 앱 타입·상태·헬스·작업 라벨입니다.
// 정리 단계는 화면에서 중단(서버 다운, `STOPPED`)·비활성(백업 후 데이터 삭제, `DISPOSED`)이라고 부릅니다(S15P31A406-364).
import type { AppType, Operation } from '@/api/lifecycle'
import type { AppStatus, Health } from '@/api/service'
import type { StatusTone } from '@/components/common/StatusBadge.vue'

/** 앱 타입(API 명세서 `AppType`) 이름 */
export const TYPE_LABEL: Record<AppType, string> = {
  STATIC_WEBSITE: '정적 웹',
  FE_ONLY: '프론트엔드',
  FE_BE: '프론트엔드 + 백엔드',
  FE_BE_DB: '프론트엔드 + 백엔드 + DB',
}

/** 서비스 유형 이름. 앱 DB를 쓰는 FE_BE 앱은 「프론트엔드 + 백엔드 + DB」로 보여 줍니다(OPS-01 `usesAppDatabase`, S15P31A406-476). */
export function serviceTypeLabel(type: AppType, usesAppDatabase: boolean): string {
  return type === 'FE_BE' && usesAppDatabase ? TYPE_LABEL.FE_BE_DB : TYPE_LABEL[type]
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
