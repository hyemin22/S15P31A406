// 시나리오 기본값. k6 시나리오와 전송량 사전 계산(estimate.mjs, Node)이 같은 값을 쓰도록 k6 모듈을 가져오지 않는 파일에 둡니다.
// 환경 변수(같은 이름)로 바꿀 수 있습니다. 근거는 계획 8.3과 README 「시나리오별 주요 설정」에 있습니다.
export const DEFAULTS = {
  st01: { RATES: [50, 100, 200, 300, 400, 600, 800], HOLD_SEC: 180, RAMP_SEC: 10, HOLD_LAST_SEC: 0, PRE_VUS: 200, MAX_VUS: 2000 },
  // ST-09는 ST-01 스크립트에 마지막 단계 추가 유지만 더합니다(run.sh).
  st09: { HOLD_LAST_SEC: 120 },
  st02: { RATES: [5, 15, 30, 50], HOLD_SEC: 180, RAMP_SEC: 10, PRE_VUS: 100, MAX_VUS: 3000 },
  st03: { USERS: [300, 1000, 2000, 3000, 5000], HOLD_SEC: 300, RAMP_SEC: 30, POLLS: 6, THINK_SEC: 10 },
  // ST-04는 같은 순간에 첫 방문을 시작하는 사용자 수(동시 큰 파일 수)를 단계로 올립니다(S15P31A406-604).
  // 사이드카(S15P31A406-595 뒤 한도 512Mi, pod 3개)는 진행 중 요청 × 파일 크기 × 최대 약 4배(추정)를 메모리에 둡니다.
  // 큰 파일 4MB면 pod당 동시 약 32~128개, 전체 약 100~380개라 그 앞뒤를 지나도록 50 → 400명으로 올립니다.
  st04: { USERS: [50, 100, 200, 400], WAVES: 3, WAVE_SEC: 20 },
  st05: { USERS: 150, DURATION_SEC: 420, THINK_SEC: 10 },
  st06: { RATE: 1.7, DURATION_SEC: 230, PRE_VUS: 50, MAX_VUS: 1000 },
  st07: { USERS: 3000, DURATION_SEC: 210, RAMP_SEC: 30, PERIOD_SEC: 30 },
  st08: { USERS: 300, DURATION_SEC: 1800, RAMP_SEC: 30, POLLS: 6, THINK_SEC: 10, SLICE_SEC: 600 },
};

// 포털 액세스 토큰 수명 5분 안에 끝나도록 둔 실행 시간 상한(초).
export const PORTAL_TOKEN_MAX_SEC = 240;
