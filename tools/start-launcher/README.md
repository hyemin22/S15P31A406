# GSCode 시작 도우미

사용법·서버 설정·실행 주소·검증 절차는 [시작 도우미 안내](../../docs/wiki/03-conventions/start-launcher.md)를 따릅니다. 관련 이슈: S15P31A406-214·107·109.

- 1.1.18: EXE 파일명 사용자 티켓과 설치 중 Git 작성자 조회를 제거했습니다. 포털의 설치 확인에서 현재 사용자와 도우미를 로컬 POST로 연결합니다. `identity_connection_test.ps1`은 실제 HTTP·proof·Origin·취소·구버전 호환을 검사합니다(S15P31A406-470, ADR 0057).
- 1.1.18의 Codex 설정 호환: MCP의 정상 boolean `enabled`를 허용하고 전환·설정 준비에서 URL만 갱신해 true/false·주석을 보존합니다. `codex_mcp_enabled_test.ps1`은 반복 실행·롤백·잘못된 옵션 거절·동시 변경 보호를, `setup_support_actions_test.ps1`·`setup_clients_test.ps1`은 새 PowerShell의 실제 Preflight/Configure를 검사합니다.
- 1.1.18 리뷰 보완: 원격 작성자 조회와 파일 저장을 분리해 조회 중 취소·브라우저 연결 종료 뒤 파일을 갱신하지 않습니다. 실패한 이전 정보는 보존하되 자동 적용을 막고, 포털 기획·개발은 작성자 연결 성공 후에 허용합니다. 실제 HTTP 8개 사례와 포털 실행 조건을 검사합니다.
- installer/GSCode-Setup.nsi: 공통 NSIS 설치기 원본입니다. 기존 설치를 확인하고 신규 설치 또는 복구·제거로 안내합니다. 1.1.0은 WSL2·Docker Desktop·Git을 필수로 준비하고 Codex·Claude 중 하나 이상을 선택합니다. 기존 외부 프로그램을 재사용합니다(S15P31A406-470).
- build-installer.ps1: NSIS 컴파일러와 백엔드 JAR·공개 연결 설정으로 사전 빌드 EXE와 검증 메타데이터를 만듭니다. 생성 결과·컴파일러는 build/에 두고 커밋하지 않습니다.
- launcher.json: AI 플러그인과 분리한 도우미 버전·프로토콜·지원 기능의 원본입니다.
- windows/GSCode.Setup.psm1·Setup-Support.ps1: NSIS가 호출하는 OS 조회·설치 위치 검증·데스크톱 앱 설정 연결입니다. 설치 순서와 화면은 NSIS가 관리합니다.
- windows/GSCode.Wsl.psm1·Prepare-Wsl.ps1: 필요한 경우에만 UAC로 공식 WSL 설치·업데이트를 실행하고 재부팅 필요·권한 취소를 구분합니다. 배포판을 자동 설치하지 않습니다. GSCode.ContainerRuntime.psm1은 로컬 Docker Desktop WSL2 Linux 엔진을 검사합니다.
- tests/wsl_runtime_test.ps1: OS 설치를 대체해 기존 WSL 재사용·설치·업데이트·재부팅·권한 취소·실패와 Docker 엔진 판정을 검사합니다.
- 1.1.1: 486의 서버 전환 동의·선택한 AI의 설정 백업/복구·설치 확인 수정을 WSL 흐름에 통합했습니다. setup_connection_test.ps1·setup_state_test.ps1로 기존/새 서버·취소·복원·사용자 설정 보존을 검증합니다.
- 1.1.2: 서버 변경 확인창 없이 설치 파일의 설정으로 업데이트하고, 로컬 포털 gscode.localhost의 설치 확인 응답을 허용합니다. nsis_test.ps1 -ConnectionOnly는 자동 전환·실패 복구·사용자 파일 보존만 집중 검사합니다.
- 1.1.3: 웹 설치 확인에도 WSL2 항목을 추가했습니다. 설치기와 동일한 버전·Windows 기능 기준을 사용하며, 이전 도우미의 응답에 WSL이 없으면 해당 항목만 미확인으로 표시합니다.
- 1.1.6: 재부팅이 필요하면 EXE·설치 위치·AI 선택을 보관하고 현재 사용자 RunOnce에 한 번 등록합니다. 지금/나중 재부팅 선택 후 같은 계정으로 로그인하면 설치기가 다시 열립니다. setup_resume_test.ps1과 nsis_test.ps1 -ResumeOnly는 캐시·복원·격리 등록·완료 후 정리를 검사하며 실제 재부팅은 하지 않습니다(S15P31A406-470 후속).
- Docker 공식 설치기의 「Close and restart」도 이어가도록 설치기를 열기 전에 재개를 등록합니다. nsis_test.ps1의 가짜 외부 설치기는 진입 시 등록을 확인하고 성공·실패·재부팅 시작(1641)을 재현합니다. 실제 Docker 설치나 재부팅은 수행하지 않습니다.
- 첫 설치 중 AI 앱이 설정을 생성하면 백업 직전에 연결 계획을 다시 조회합니다. setup_backup_test.ps1은 실제 설치 진입점의 최초 백업과 안전한 실패 진단을, nsis_test.ps1 -FirstInstallOnly는 외부 준비 중 생긴 설정을 보존하면서 설치가 완료되는지 검사합니다.
- tests/setup_test.ps1·nsis_test.ps1: 독립 버전·다중 도구 기록·경로 검증과 실제 NSIS의 격리 설치·실패 복구·재설치·제거를 검사합니다.
- tests/nsis_ui_test.ps1: nsis_test가 출력한 fixture에서 자동 확인·신규 설치·복구 기본 선택·제거의 실제 화면 이동을 검사합니다. Windows 대화형 세션에서 실행합니다.
- 구성 요소 선택 화면은 시스템 조회를 기다리지 않고 표시합니다. 실제 상태 확인은 설치 시작 후 NSIS 작업 스레드에서 먼저 수행하며, 이미 설치된 프로그램은 재사용합니다. `setup_probe_test.ps1`은 WSL 중복 조회 제거를, `nsis_test.ps1 -ComponentsOnly`와 `nsis_components_test.ps1`은 복구 화면 전환·지연 중 응답·조회 실패 시 설치 차단을 검사합니다(S15P31A406-470).
- tests/setup_clients_test.ps1: 새 PowerShell의 실제 NSIS 설정 진입점으로 두 앱의 설정·재실행·등록·기존 설정 보존을 검사합니다. nsis_test.ps1의 -RealClients는 실제 설치 EXE와 설치된 앱 탐지까지 포함하며 두 검사 모두 임시 AI 설정을 사용합니다.

- windows/: Windows PowerShell 5.1 설치·실행·기획서 전달·Clone. 한국어 문자열은 PowerShell 5.1이 읽도록 UTF-8 BOM을 유지합니다.
- 1.1.14: 기획 직후에는 `Open-Project.ps1 -PrepareOnly -WorkspaceRoot`로 Clone·PLAN 전달만 수행하여 Claude·ChatGPT의 현재 채팅을 유지합니다. `repository_test.ps1`은 두 도구의 새 대화 미실행·현재 작업 영역 내 준비·반복 실행·포털 재개·사용자 수정 보존과 작업 영역 밖 경로 거절을 실제 Git으로 검사합니다(S15P31A406-536).
- 1.1.15: 기획 중 새 저장소는 `기획 폴더/app-<번호>` 한 단계만 사용하고 이동 후 실제 Git 접근을 확인합니다. 위치를 Clone 전에 기록해 PLAN 전달 실패 후 포털 재개·재시도에서도 같은 저장소를 재사용합니다. 기존 저장소 경로는 유지합니다. `repository_test.ps1`은 긴 설명·프로젝트명과 인계 실패 후 중복 Clone 방지도 검사합니다(S15P31A406-536).
- 1.1.16: Claude 설정에 대소문자만 다른 프로젝트 경로가 있어도 준비·연결 변경·복구가 두 키를 보존합니다. Windows PowerShell 5.1의 JSON 변환 대신 .NET 기본 읽기와 정확한 키 접근을 사용합니다. `desktop_settings_test.ps1`·`setup_state_test.ps1`·`claude_test.ps1`은 프로젝트 기록·다른 연결·사용자 동시 변경 보존을 검사하며, ChatGPT 설정과 실행 경로는 기존 회귀 검사로 확인합니다(S15P31A406-541).
- Install-GSCode-Claude.cmd / Install-GSCode-Codex.cmd: 설치 진입점 원본입니다. 다운로드 ZIP에는 선택한 도구의 파일 하나를 `GSCode-Claude-설치하기.cmd` 또는 `GSCode-Codex-설치하기.cmd`로 이름을 바꿔 담습니다. 포털의 도구·Docker 선택을 manifest로 받아 선택 창 없이 설치합니다.
- tests/: 사용자 레지스트리·Codex 인증을 바꾸지 않는 자동 검증. 테스트 임시 폴더를 출력하고 보존합니다.
- windows/Call-Mcp.ps1: 대화에 GSCode 도구가 노출되지 않을 때 ChatGPT 앱에 포함된 엔진의 app-server로 같은 OAuth·MCP를 호출합니다. 독립 CLI를 찾거나 설치하지 않습니다. `powershell -NoProfile -File tools/start-launcher/tests/mcp_tool_test.ps1`로 격리 JSON-RPC·입력 경계·서버 주소 일치·생성 승인 전 차단·오류 출력 비노출을 검증합니다.

API의 다운로드 ZIP은 Gradle이 원본을 빌드 리소스로 포함해 만듭니다. 도우미 원본을 그대로 더블클릭하면 bundle.json이 없으므로 설치하지 않습니다. 배포 API의 ZIP으로 검사하세요.

검사 순서: prerequisites_test.ps1 → 백엔드 PluginApiTest → launcher_test.ps1 → connection_test.ps1 → desktop_ca_test.ps1 → repository_test.ps1 → bundle_test.ps1 → codex_setup_test.ps1 → session_test.ps1. connection 검사는 격리된 JSON-RPC 프로세스와 인증 복구 상태 전이를, desktop_ca 검사는 격리한 CODEX_HOME의 앱 CA 설정·보존을 확인합니다. codex_setup 검사는 독립 CLI 없이 앱용 플러그인·MCP 설정의 준비·반복 실행·기존 설정 보존을 검증합니다. session 검사는 OS 앱 실행을 대체해 실제 Run-Codex.ps1의 데스크톱 URL·작업 위치·프롬프트·플러그인 언급 전달을 확인합니다. 준비 완료 상태뿐 아니라 첫 설치·버전 갱신으로 실제 Initialize-GSCodeCodex가 실행되는 상태에서도 앱 열기 요청이 이어지는지 검사하며, 실제 작업 프로세스의 콘솔 미생성·종료 후 같은 요청 3회 재실행도 확인합니다. 실제 사용자 로그인·LLM 호출·전역 레지스트리 변경은 하지 않습니다.

1.0.0 설치기는 [GitLab CI에서 빌드·검증하고 비공개 S3에 발행](ci/README.md)합니다. master의 관련 변경은 자동, 나머지는 수동 실행합니다. 설치기 전용 버킷의 버전/원본 ZIP 체크섬 경로에 저장하고 포털 API가 서버와 맞는 EXE를 검증해 전달합니다. 서버 재기동 때 빌드하지 않습니다.

1.1.4 (509)의 AI 준비는 데스크톱 앱만 확인합니다. 독립 CLI 설치·탐지 대신 `GSCode.Apps.psm1`과 `GSCode.AppSettings.psm1`을 사용합니다. `desktop_apps_test.ps1`은 앱 설치/미설치·CLI 없음을, `desktop_settings_test.ps1`은 설정 준비·보존·전환 롤백을 검사합니다. 470의 WSL2·Docker 필수 준비와 설치기의 주소로 자동 전환하는 정책을 유지합니다. 자세한 변경 계약은 [ADR 0050](../../docs/wiki/02-architecture/adr/0050-desktop-app-prerequisites-without-cli.md)을 참고하세요.

1.1.5 (509)는 NSIS·ZIP 설치에서 ChatGPT를 `winget install --id 9PLM9XGG6VKS --exact --source msstore --no-upgrade`로 설치합니다. user/machine 범위를 강제하지 않습니다. 1.1.7부터 아래 자동화 정책을 적용합니다. 설치 종료 후 앱을 재탐지하고 취소·실패·재부팅 필요 시 다음 설정으로 진행하지 않습니다. `prerequisites_test.ps1`과 `nsis_test.ps1 -MakensisPath <경로> -DesktopAppsOnly`로 인수와 실패 분기를 검사합니다. NSIS 테스트는 winget 실행 파일만 fixture 기록기로 대체하고 실제 사용자 앱은 설치·제거하지 않습니다.

`tests/status_file_test.ps1`은 상태 조회의 일시 잠금·원자적 교체·지속 잠금 실패와 원본 보존을 실제 파일 핸들로 검사합니다.

1.1.7 (470)은 Docker 엔진·WinGet 준비를 최대 5분 자동 확인하고 Git을 기본 옵션으로 무인 설치합니다. ChatGPT는 숨은 프로세스에서 --silent --accept-source-agreements --accept-package-agreements를 적용해 터미널 Y 입력을 없앱니다. 로그인 다운로드의 단기 티켓으로 받은 이름·이메일은 GSCode 저장소의 로컬 Git 작성자 설정에 사용하며 전역·직접 지정 설정을 보존합니다. git_identity_test.ps1은 실제 Git 보존 검사를, prerequisite_automation_test.ps1과 nsis_test.ps1 -AutoPrerequisitesOnly는 준비·시간 초과를 검사합니다. 전달과 재부팅 캐시 계약은 docs/wiki/03-conventions/start-launcher.md를 따릅니다.

1.1.8은 Setup-Support의 로그인 정보·Docker·WinGet 액션에 필요한 모듈을 직접 불러옵니다. setup_support_actions_test.ps1은 새 PowerShell에서 실제 진입점과 import를 실행해 모듈 의존성 누락의 재발을 검사합니다. 조회만 fixture로 대체하고 OS 설치·사용자 설정은 변경하지 않습니다.

1.1.9는 WSL 재부팅 요구를 보관한 뒤 Docker를 --quiet로 먼저 설치하고 재부팅 선택을 한 번 안내합니다. Docker 이용 조건은 앱 첫 실행에서 확인합니다. nsis_test.ps1 -CombinedRestartOnly는 WSL 3010 이후 Docker 설치·요청 횟수·외부 오류·재개를 확인합니다. Windows가 설치 전 재부팅을 강제하는 환경은 추가 재부팅이 필요할 수 있습니다.

1.1.10은 Windows 기본 WSL 설치/업데이트에 숨긴 실제 콘솔을 제공하고, 초기 프로그램·연결·파일 검증·로그인 준비를 Preflight 한 프로세스로 합칩니다. wsl_bootstrap_test.ps1과 setup_support_actions_test.ps1로 실제 콘솔 핸들·새 프로세스 준비·변조 차단을 검사합니다. 구성 요소 화면 전환과 재부팅 합산·설정 복원 동작을 유지합니다.
