# 05. 보안

GSCode의 보안 점검·테스트 관련 설계와 운영 규칙을 모은다.

- [에이전틱 모의해킹 하네스 설계](pentest-harness.md): 블랙박스 외부 점검, 격리 MicroVM, 모델 래더, 에스컬레이션·수렴 정지, 가드레일 대응, 증거·리포팅
- [교전 수칙(RoE)](rules-of-engagement.md): 프런티어 모델 티어가 매 런 로드하는 인가 문서 — 인가·범위·격리 보장·허용/금지·킬스위치

관련 결정: [ADR 0055 — 격리 MicroVM 에이전틱 모의해킹](../02-architecture/adr/0055-agentic-pentest-isolated-microvm.md)
