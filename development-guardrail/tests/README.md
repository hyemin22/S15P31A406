# tests

가드레일 자체의 테스트입니다. 검사 코드(`checks/`)와 플러그인 매니페스트처럼 가드레일이 제공하는 것을 검증합니다.

| 폴더 | 내용 |
| --- | --- |
| [`gscode-plan/`](gscode-plan/README.md) | 기획 스킬 `gscode-plan`의 Mock MCP 서버, 검증 드라이버, 자동 테스트, 계약 초안 (MVP) |
| `policies/` | 규칙 파일(`policies/`)의 머리말·본문 절 형식과 탐지 방법을 쓰지 않았는지 확인합니다. `python -m unittest discover -s development-guardrail/tests/policies` |
