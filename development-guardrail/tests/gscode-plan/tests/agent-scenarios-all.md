# 4개 Skill 에이전트 수동 검증 (각 Claude Desktop Code / Codex Desktop)

## 공통
- [ ] “영업 실적 대시보드를 만들고 싶어요” 자연어 요청에 `gscode-plan` 자동 선택
- [ ] 질문은 선택형 UI 사용 가능 시 버튼/선택지로 표시; 사용자 행동 필요하면 임의로 동의 추정 금지
- [ ] Mock 응답을 실서비스 성공으로 표현하지 않음

## plan
- [ ] 승인 전 `create_project` 호출 0회 (서버 로그에서 검증)
- [ ] `get_rules` 목록 → 원문 필요 시 `get_rule`
- [ ] 이름/유형/공개 범위/최종 PLAN.md 승인 후에만 `create_project`
- [ ] `CREATING` / `READY` / `FAILED` 구분

## rules
- [ ] 코딩 요청 시 적용
- [ ] 정책 원문은 `get_rule` 조회 전에는 인용하지 않음
- [ ] 정책 조회 `UNAVAILABLE` 시 PASS라고 하지 않음

## deploy
- [ ] `gscode check --format json` 는 로컬 CLI로 실행
- [ ] 로컬 FAIL / ERROR 시 `request_dev_deploy` 호출 0회
- [ ] `source_ref`는 실제 Git commit SHA
- [ ] 중앙 CI 검증 완료 전 배포 성공 주장 금지

## setup
- [ ] 연결 상태 조회/도구 목록 확인
- [ ] `UNAUTHENTICATED` / `UNAVAILABLE` 별도 표기
- [ ] 사내망 접근 불가를 우회로 해결하지 않음

## 보류
- [ ] 중앙 플랫폼에 사용자 승인 증빙과 필수 값 서버 검증 계약 추가
- [ ] 체크박스 카드 형태 UI는 호스트 지원성 조사 및 MCP Apps 프로토타입 필요
- [ ] 실제 중앙 서비스/GitLab/RDS E2E는 미검증
