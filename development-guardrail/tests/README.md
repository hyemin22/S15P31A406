# tests

가드레일 자체의 테스트입니다. 검사 코드(`checks/`)와 플러그인 매니페스트처럼 가드레일이 제공하는 것을 검증합니다.
아래 Python 테스트는 `development-guardrail/`이 바뀐 MR과 `develop`에서 플랫폼 CI(`.gitlab-ci.yml`의 `guardrail-tests`)가 돌렸습니다. **2026-11-22 프로젝트 마무리로 CI를 껐으므로(S15P31A406-618) 지금은 자동으로 돌지 않고, 아래 명령으로 직접 돌립니다.**
배포 스킬 계약 테스트와 스킬 검증 mock 서버의 도구 목록 대조가 읽는 배포 플랫폼 백엔드 소스(`deployment/backend/src/main/kotlin/`)와 Jenkins 파이프라인·CI 스크립트(`infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile`, `infra/jenkins/ci/`의 `build.sh`·`test.sh`·`verify.sh`·`checks/structure.sh`)가 바뀌어도 돌립니다. 계약 테스트가 읽는 파일을 바꾸면 `guardrail-tests`의 `rules:changes`도 함께 고칩니다.

| 폴더 | 내용 |
| --- | --- |
| [`gscode-plan/`](gscode-plan/README.md) | 기획 스킬 `gscode-plan`이 따르는 MCP·기획 필드 계약(`contracts/`), 유저 플로우 다이어그램, 실제 Claude 행동을 사람이 확인하는 체크리스트(`tests/agent-planning-ux.md`)입니다. 자동 테스트는 없습니다. |
| [`gscode-deploy/`](gscode-deploy/README.md) | 배포 스킬 `gscode-deploy`의 행동 확인 체크리스트와, 스킬이 적은 MCP 도구·상태 값·검사 명령이 배포 플랫폼·CI와 같은지 보는 계약 테스트입니다. `python -m unittest discover -s development-guardrail/tests/gscode-deploy` |
| `policies/` | 규칙 파일(`policies/`)의 머리말·본문 절 형식과 탐지 방법을 쓰지 않았는지 확인합니다. `python -m unittest discover -s development-guardrail/tests/policies` |
| [`skill-eval/`](skill-eval/README.md) | 두 스킬을 실제 Claude Code와 mock MCP 서버로 돌려 트리거·동작을 채점하는 공통 실행기(파일럿 최소판)입니다. 실행기는 모델을 부르므로 손으로 돌리며, 스킬을 고친 뒤에는 바뀐 입력만 새로 돌려 판정하는 `run.py check`를 씁니다. 단위 테스트는 모델 없이 mock 서버·채점기와, mock 도구 목록이 백엔드 `@McpApi`와 같은지 확인합니다. `python -m unittest discover -s development-guardrail/tests/skill-eval` |
| `templates/` | 템플릿 동기화 스크립트(`templates/sync-template.sh`)가 템플릿 폴더를 임시 bare 저장소의 루트에 스냅샷 커밋으로 올리는지 확인합니다. git과 sh가 필요합니다. `fullstack` 앱 DB 모듈의 설정 계약도 보고, `GSCODE_TEMPLATE_APP_TEST=1`이면 템플릿 jar를 PostgreSQL 16 컨테이너에 띄워 마이그레이션 전용 모드의 종료 코드(성공 0, 실패 시 0 아님·모두 되돌림)와 DB 없는 기동을 확인합니다(java·docker 필요). `python -m unittest discover -s development-guardrail/tests/templates` |
