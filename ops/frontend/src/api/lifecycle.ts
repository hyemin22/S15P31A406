// 비활성 서비스 정리(LC-*) API.
// 백엔드 API가 아직 없어서, 디자인 프로토타입과 같은 표본 데이터를 돌려줍니다.

/** 비활성 서비스 처리 단계. 감지 → 현업자 알림 → 중지 → 보관 → 폐기 순서로 진행합니다. */
export type LifecycleStage = 'DETECTED' | 'NOTIFIED' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'

export interface InactiveService {
  projectId: number
  name: string
  ownerName: string
  stage: LifecycleStage
  lastAccessedAt: string
  /** 현업자 알림 후 응답이 없던 일수. 알림 단계에서만 값이 있습니다. */
  noResponseDays: number | null
  /** 단계에 들어간 일시 (감지일, 중지일, 보관일 등) */
  stageChangedAt: string
}

export interface LifecycleEvent {
  title: string
  detail: string
  /** 끝난 단계, 주의가 필요한 다음 단계, 아직 오지 않은 단계 */
  state: 'DONE' | 'WARNING' | 'PENDING'
}

const INACTIVE_SERVICES: InactiveService[] = [
  {
    projectId: 11,
    name: 'Legacy API',
    ownerName: '박민수',
    stage: 'NOTIFIED',
    lastAccessedAt: '2026-09-01T09:00:00+09:00',
    noResponseDays: 5,
    stageChangedAt: '2026-10-06T09:00:00+09:00',
  },
  {
    projectId: 4,
    name: '주간 실적 보고',
    ownerName: '홍길동',
    stage: 'NOTIFIED',
    lastAccessedAt: '2026-09-13T17:30:00+09:00',
    noResponseDays: 1,
    stageChangedAt: '2026-10-12T09:00:00+09:00',
  },
  {
    projectId: 12,
    name: '3분기 보고서',
    ownerName: '최지연',
    stage: 'DETECTED',
    lastAccessedAt: '2026-09-12T15:00:00+09:00',
    noResponseDays: null,
    stageChangedAt: '2026-10-13T00:00:00+09:00',
  },
  {
    projectId: 13,
    name: '구 재고 조회',
    ownerName: '정우진',
    stage: 'STOPPED',
    lastAccessedAt: '2026-08-20T10:00:00+09:00',
    noResponseDays: null,
    stageChangedAt: '2026-10-05T00:00:00+09:00',
  },
  {
    projectId: 14,
    name: '2024 행사 신청',
    ownerName: '이영희',
    stage: 'ARCHIVED',
    lastAccessedAt: '2026-07-01T10:00:00+09:00',
    noResponseDays: null,
    stageChangedAt: '2026-09-01T00:00:00+09:00',
  },
]

/** LC-01 비활성 서비스 목록 */
export async function getInactiveServices(): Promise<InactiveService[]> {
  return INACTIVE_SERVICES.map((service) => ({ ...service }))
}

/** 서비스 하나의 비활성 처리 이력 */
export async function getLifecycleEvents(projectId: number): Promise<LifecycleEvent[]> {
  if (projectId !== 11) {
    return []
  }
  return [
    { title: '감지', detail: '10.06 · 30일 미접속', state: 'DONE' },
    { title: '현업자 알림', detail: '10.06 · Teams', state: 'DONE' },
    { title: '관리자 알림', detail: '10.09 · 3일 무응답', state: 'DONE' },
    { title: 'S3 백업 후 중지 예정', detail: '10.13 · 7일 무응답', state: 'WARNING' },
    { title: '보관 (30일 후) · 폐기 (60일 후)', detail: '', state: 'PENDING' },
  ]
}
