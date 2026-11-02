# GSCode 시작 도우미

사용법·서버 설정·실행 주소·검증 절차는 [시작 도우미 안내](../../docs/wiki/03-conventions/start-launcher.md)를 따릅니다. 관련 이슈: S15P31A406-214·107·109.

- windows/: Windows PowerShell 5.1 설치·실행·기획서 전달·Clone. 한국어 문자열은 PowerShell 5.1이 읽도록 UTF-8 BOM을 유지합니다.
- Install-GSCode-Claude.cmd / Install-GSCode-Codex.cmd: 설치 진입점 원본입니다. 다운로드 ZIP에는 선택한 도구의 파일 하나를 `GSCode-Claude-설치하기.cmd` 또는 `GSCode-Codex-설치하기.cmd`로 이름을 바꿔 담습니다. 포털의 도구·Docker 선택을 manifest로 받아 선택 창 없이 설치합니다.
- tests/: 사용자 레지스트리·Codex 인증을 바꾸지 않는 자동 검증. 테스트 임시 폴더를 출력하고 보존합니다.
- windows/Call-Mcp.ps1 (0.4.3): 대화에 GSCode 도구가 노출되지 않을 때 같은 OAuth·MCP를 공식 app-server로 호출합니다. 새 AI 대화는 실행하지 않습니다. `powershell -NoProfile -File tools/start-launcher/tests/mcp_tool_test.ps1`로 실제 격리 JSON-RPC·입력 경계·서버 주소 일치·생성 승인 전 차단·오류 출력 비노출을 검증합니다.

API의 다운로드 ZIP은 Gradle이 원본을 빌드 리소스로 포함해 만듭니다. 도우미 원본을 그대로 더블클릭하면 bundle.json이 없으므로 설치하지 않습니다. 배포 API의 ZIP으로 검사하세요.

검사 순서: prerequisites_test.ps1 → 백엔드 PluginApiTest → launcher_test.ps1 → connection_test.ps1 → desktop_ca_test.ps1 → repository_test.ps1 → bundle_test.ps1 → codex_setup_test.ps1 → session_test.ps1. connection 검사는 격리된 실제 JSON-RPC 프로세스와 인증 복구 상태 전이를, desktop_ca 검사는 격리한 CODEX_HOME의 앱 CA 설정·보존을 확인합니다. codex_setup 검사는 별도 설정을 가진 자식 프로세스에서 실제 Codex CLI로 플러그인 설치와 MCP 등록·기존 설정 보존을 검증합니다. session 검사는 외부 CLI·설정 API·OAuth 전송·OS 앱 실행을 대체해 실제 Run-Codex.ps1의 연결 검사·데스크톱 URL·작업 위치·프롬프트·플러그인 언급 전달을 확인합니다. 준비 완료 상태뿐 아니라 첫 설치·버전 갱신으로 실제 Initialize-GSCodeCodex가 실행되는 상태에서도 앱 열기 요청이 이어지는지 검사하며, 실제 작업 프로세스의 콘솔 미생성·종료 후 같은 요청 3회 재실행도 확인합니다. 실제 사용자 로그인·LLM 호출·전역 레지스트리 변경은 하지 않습니다.
