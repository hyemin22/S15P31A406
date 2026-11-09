# GSCode 시작 도우미 (Windows + Codex / Claude Code)

관련: S15P31A406-214·107·109, [ADR 0027](../02-architecture/adr/0027-windows-start-launcher.md).

> 방향 변경(2026-11-04, S15P31A406-470): C# Tray 제안과 후속 설치 통합을 철회하고 기존 PowerShell 도우미를 유지합니다. NSIS 1.1.0부터 WSL2·Docker Desktop을 필수로 준비합니다([ADR 0049](../02-architecture/adr/0049-wsl-docker-local-runtime.md)). [PGlite 호환성 검증 도구](../../../tools/pglite-probe/README.md)는 선택 도구로 보존합니다.

## Docker WSL2 엔진 준비 판정 (1.1.13, S15P31A406-470)

실제 VM에서 Docker의 로컬 Linux 엔진이 `microsoft-standard-WSL2` 커널로 응답하지만 `wsl --list --running --quiet`는 성공 코드와 빈 목록을 반환하는 경우를 확인했습니다. 이전 설치기는 목록에 `docker-desktop`이 없으면 미준비로 판단하여 5분 알림과 재시도를 반복했습니다. 같은 현상을 관리자·일반 사용자 권한과 실행 중인 설치기의 `ProbeDocker`에서 재현했습니다.

1.1.13은 설치된 Docker Desktop의 CLI로 고정된 로컬 파이프에 한 번 질의하여 Linux OS와 실제 WSL2 커널을 함께 확인합니다. 배포판 이름·목록에는 의존하지 않으며, Windows 엔진·LinuxKit/Hyper-V 커널·불완전한 응답·WSL2를 명시적으로 끈 설정은 통과시키지 않습니다. 원격 Docker context와 환경변수는 계속 사용하지 않습니다. Docker 설정·권한·배포판은 자동 변경하지 않습니다. `wsl_runtime_test.ps1`은 WSL 목록 조회 없이 통과하는 정상 커널과 다른 엔진·빈 커널의 거절을 검사합니다.

## 설치 실패 종료 화면 (1.1.12, S15P31A406-470)

설치 도중 실패하면 후속 섹션을 중단하고 기존 백업·롤백 처리를 마친 뒤 「GSCode 설치 실패」 화면으로 자동 이동합니다. 진행 화면에 멈추거나 성공 완료 화면으로 넘어가지 않습니다. 실패한 단계·종료 코드·안전한 오류 안내와 복원 결과를 스크롤·복사 가능한 읽기 전용 영역에 모으며, 「닫기」·창의 X·Esc로 종료할 때 실패 종료 코드를 유지합니다. 오류 확인 팝업은 요약 화면으로 대체하고 Docker·WinGet 준비 대기의 재시도/취소 선택은 유지합니다.

기존 설치 확인 실패도 같은 종료 화면으로 넘겨 환영 화면에서 멈추지 않게 합니다. 관리자 권한 요청 취소(1223)는 취소 화면으로, 외부 설치기가 재시작을 시작한 1641은 재시작 안내로 구분합니다. 정상적인 재시작 대기(3010)는 기존 지금/나중 선택 화면을 유지합니다. 복원에 실패하면 보존한 백업과 담당자 복구 안내를 함께 표시하며 성공으로 처리하지 않습니다.

`nsis_ui_test.ps1`은 초기 조회·WSL·Docker·AI 설정·복원·Windows 등록 실패에서 자동 화면 전환, 후속 작업 중단·복원, 사용자 PLAN 보존, 성공 안내 미노출과 실패 코드 종료를 검사합니다. `nsis_components_test.ps1`은 조회 실패·누락·시간 초과의 실패 화면과 설정 보존을 검사합니다. 모두 임시 폴더·격리 레지스트리의 NSIS fixture를 사용하며 실제 프로그램 설치·재부팅은 하지 않습니다.

## 재시작 대기·설치 단계 안내 (1.1.11, S15P31A406-470)

재시작이 필요한 정상 경로는 `Abort`로 중단하지 않습니다. 후속 프로그램·GSCode 설정 단계를 건너뛰고 「재시작 후 설치를 계속합니다」 화면에서 지금/나중 재시작을 선택합니다. 기본값은 나중이며 종료 코드는 3010입니다. WSL·Docker를 준비한 뒤 한 번 재시작하는 순서와 재개 전 상태 재검사는 유지합니다. 실제 실패·권한 취소·외부 설치기의 재시작 시작(1641)은 별도로 처리합니다.

재개 파일 보관 때 현재 사용자 바탕화면에 임시 「GSCode 설치 계속」 바로가기를 만듭니다. 로그인 후 자동 실행이 되지 않으면 이 바로가기로 보관한 EXE의 `/RESUME`를 실행하여 AI 선택·설치 위치를 복원합니다. 완료·제거 때 GSCode가 만든 바로가기를 정리하며 사용자가 같은 이름으로 만든 다른 대상의 바로가기는 덮어쓰거나 지우지 않습니다. 테스트의 바로가기는 임시 폴더로 격리합니다.

긴 설치 단계는 창 상단에 현재 작업과 기다릴 이유·필요한 사용자 행동을 표시합니다. 완료 화면은 AI 앱 다시 열기 → 로그인·연결 동의 → 포털 새로고침·설치 여부 확인 순서로 안내합니다. `setup_resume_test.ps1`은 바로가기 생성·재사용·소유권 보존·정리를, `nsis_test.ps1 -CombinedRestartOnly`와 `nsis_ui_test.ps1`은 후속 설정 차단·재개·실패 표시 없는 재시작 화면·나중 기본값·3010 종료를 검증합니다. UI fixture는 실제 PC를 재시작하지 않습니다.

준비 상태 보고서에서 이미 확인한 Git·AI 앱은 즉시 재사용하여 각 항목마다 WSL·Docker까지 전체 조회하던 대기를 줄입니다. 새로 설치한 앱은 설치 후 재탐지하며 미설치·조회 실패를 성공으로 처리하지 않습니다. `nsis_test.ps1 -DesktopAppsOnly`는 기존 앱 재사용 때 전체 조회 반복 방지와 신규 설치 후 검증·실패·재시작을 검사합니다.

## 설치 자동화와 로그인 사용자 Git 설정 (1.1.10, S15P31A406-470)

1.1.10은 최초 WSL 설치가 출력 리다이렉션·콘솔 없는 실행에서 즉시 1로 끝나던 문제를 수정합니다. `--install`·`--update`는 숨긴 실제 콘솔에서 실행해 종료 코드를 받고, 버전 조회는 기존의 읽기 전용 출력 캡처를 유지합니다. 재시작 직후 상태 조회가 일시적으로 미확인인 경우 짧게 재확인하며, 준비된 WSL의 설치·UAC는 반복하지 않습니다. Ubuntu 등 배포판은 추가하지 않습니다. `wsl_bootstrap_test.ps1`은 실제 콘솔 핸들을 요구하는 EXE로 최초 설치·업데이트와 버전 조회 경로를 검사합니다.

설치 시작의 프로그램 상태·기존 연결 계획·설치 파일/위치 검증·로그인 정보 수신을 `Setup-Support.ps1 -Action Preflight` 한 프로세스로 묶습니다. 기존 연결 계획을 한 번 읽어 전달하고 165개 관리 파일의 체크섬 검사·다른 설정 보존·실패 시 중단은 유지합니다. NSIS는 프로그램 상태와 연결 결과의 누락도 검사하며 초기 문구는 실제 범위에 맞게 「설치 준비 상태」로 표시합니다. `setup_support_actions_test.ps1`은 새 프로세스의 통합 준비 성공과 변조 파일 차단을 포함합니다.

1.1.9는 WSL 설치의 3010을 즉시 재부팅하지 않고 재개 정보를 보관한 채 Docker 설치까지 진행합니다. Docker는 `--silent --override "install --quiet --backend=wsl-2 --no-windows-containers"`로 설치해 외부 설치기의 「Close and restart」 화면을 생략합니다. `--accept-license`는 전달하지 않으며 이용 조건은 Docker 앱 첫 실행에서 확인합니다. WSL·Docker 변경을 준비한 뒤 재시작 선택을 한 번 표시하고, 재부팅 후 WSL·Docker 엔진을 재검사하여 Git·AI 앱·연결 설정으로 진행합니다.

Windows·외부 설치기가 설치 전 재부팅을 요구하는 `INSTALL_REBOOT_REQUIRED_FOR_INSTALL`이나 이미 재부팅을 시작한 1641은 그대로 존중합니다. 이런 환경의 총 재부팅 횟수를 한 번으로 보장하지 않으며, 실패·취소를 설치 성공으로 처리하지 않습니다. `nsis_test.ps1 -CombinedRestartOnly`는 WSL 3010 뒤 Docker 호출, 무인 설치 인수, 정상 경로의 재시작 요청 한 번, 실패·외부 재부팅·재개를 격리 검증합니다.

1.1.8은 실제 설치기의 새 PowerShell 프로세스에서 로그인 정보·Docker·WinGet 조회 함수가 보이지 않던 모듈 의존성 누락을 수정합니다. 각 액션이 필요한 모듈을 직접 불러오며 로그인 정보 오류는 해당 단계의 안내로 표시합니다. `tests/setup_support_actions_test.ps1`은 모듈을 미리 불러오지 않은 새 PowerShell에서 공용 EXE 생략·로그인 정보 수신/저장·조회 실패 보존·Docker/WinGet 조회를 검사합니다. 외부 조회만 격리 대체하고 실제 설치 진입점과 import를 유지합니다.

복구·업데이트에서 구성 요소 선택으로 넘어갈 때는 프로그램 상태 조회를 기다리지 않고 화면을 표시합니다. 사용자가 설치를 시작하면 NSIS 설치 작업 스레드에서 상태를 먼저 확인하고, 결과가 유효한 경우에만 프로그램 설치·연결 설정으로 진행합니다. 조회 결과의 누락·실패·시간 초과는 설정 변경 전에 중단하며, 설치 상태 조회 중에도 창의 메시지 처리는 계속됩니다. WSL 상태는 전체 설치 보고서 한 번당 한 번만 조회해 웹 설치 확인과 같은 판정에 재사용합니다.

`tests/setup_probe_test.ps1`은 WSL 준비·미준비·미지원·조회 실패를 유지하면서 중복 조회가 없는지 검사합니다. `tests/nsis_test.ps1 -MakensisPath <경로> -ComponentsOnly`로 생성한 fixture를 `tests/nsis_components_test.ps1 -FixturePath <출력된 폴더>`에 전달하면, 지연된 조회와 무관한 구성 요소 화면 전환·뒤로 이동·설치 작업 중 창 응답·조회 실패 시 설정 변경 차단을 확인합니다. 테스트 mutex와 레지스트리는 실제 설치기와 격리하며 실제 프로그램 설치나 재부팅은 실행하지 않습니다.

Docker Desktop을 시작한 뒤 WSL2 Linux 엔진을 최대 5분간 자동 확인하고 준비되면 다음 단계로 진행합니다. 매번 확인을 누르는 안내창은 없애고 실행 실패·시간 초과에만 재시도·취소를 표시합니다. WinGet을 새로 준비하는 경우에도 Enter 입력 없이 자동 재탐지합니다. Git은 `--silent --scope user --no-upgrade`로 기본 옵션을 적용합니다. Docker의 `machine` 범위와 직접 이용 조건 확인은 유지합니다.

ChatGPT는 사용자 요청에 따라 `--silent --accept-source-agreements --accept-package-agreements`를 추가하고 숨은 프로세스로 설치합니다. 일반 설치에서 터미널의 Y 입력은 필요하지 않습니다. Store 로그인·Windows 권한·Docker 이용 조건과 재부팅 시점은 사용자가 확인합니다.

포털에서 로그인한 상태로 EXE를 받으면 파일명에 사용자·릴리스에 묶인 15분 설정 티켓이 붙습니다. 이름·이메일과 SSO 액세스 토큰은 파일명이나 공용 EXE에 넣지 않습니다. 설치기가 같은 서버의 `POST /api/v1/plugins/gscode/installer-identity`에 티켓을 본문으로 보내 로그인 회원의 이름·이메일만 받습니다. WSL 설치 전에 사용자별 캐시에 보관하여 재부팅 뒤에도 유지하고, 설치 완료·제거 때 캐시를 지웁니다. 파일명을 변경하거나 예전 공용 EXE를 사용하면 이 자동 설정은 생략됩니다. 티켓 만료 시 포털에서 다시 내려받습니다.

GSCode 프로젝트를 Clone·열 때 설치 위치의 `git-identity.json`으로 `git config --local user.name`, `user.email`을 설정합니다. 전역·시스템 Git 설정과 사용자가 직접 지정한 저장소 작성자는 보존합니다. GSCode가 관리하는 저장소 설정은 재설치로 받은 최신 로그인 정보로 갱신할 수 있습니다. 이름·이메일을 다시 입력하거나 별도의 MCP 로그인·프로필 조회를 요구하지 않습니다.

`git_identity_test.ps1`은 실제 임시 Git 저장소에서 한글 이름·경로, 전역 설정 보존, 기존 작성자 보존, 다른 원격·설치 위치 거절을 확인합니다. `prerequisite_automation_test.ps1`, `nsis_test.ps1 -AutoPrerequisitesOnly`는 자동 진행과 시간 초과를, `-DesktopAppsOnly`는 ChatGPT 무인 설치 인수와 실패·재부팅을 검사합니다. 실제 Store 계정·회사 PC 정책은 별도 QA입니다.

## 미설치 PC의 Docker·Git·WSL 준비 (1.1.5, S15P31A406-470)

Docker를 처음 설치할 때 1.1.4의 사용자 범위 필터가 WinGet 패키지의 `machine` 범위와 맞지 않아 `0x8A150010`(맞는 설치 파일 없음)으로 실패했습니다. 1.1.5부터 Docker는 `machine`, Git·Claude는 제공되는 `user` 범위를 사용합니다. Docker 설치의 UAC·이용 조건은 직접 확인하며, WinGet 기본 인수의 약관 자동 동의는 전달하지 않습니다. 지원 범위에 맞는 설치기가 없으면 취소로 단정하지 않고 오류 코드와 범위·Windows·CPU 확인을 안내합니다.

WSL은 WinGet을 거치지 않고 공식 `wsl --install --no-distribution --web-download`를 사용합니다. 재부팅이 필요하면 설치기를 보관하고 지금/나중 재부팅 선택을 안내합니다. 다음 로그인에서 보관한 설치기가 한 번 열립니다. `prerequisite_install_test.ps1 -MakensisPath <경로>`는 실제 NSIS 매크로·호출문과 PowerShell 명령을 패키지 범위를 재현한 EXE로 실행해 Docker·Git·Claude의 최초 설치 명령·성공·재부팅·취소·실패를 검사합니다. `wsl_runtime_test.ps1`은 WSL 미설치·설치 실패·권한 취소·재부팅·재실행을 검사합니다. 실제 프로그램 설치와 깨끗한 PC의 UAC·재부팅 검증은 별도 수동 QA입니다.

`claude_prerequisites_test.ps1`도 독립 CLI 설치 기대값을 제거하고 데스크톱 앱·Git의 미설치와 재사용을 검사합니다. NSIS fixture는 임시 폴더·테스트 레지스트리·별도 설치 잠금을 사용하므로 사용자 설치 창과 경쟁하지 않습니다.

## 데스크톱 앱 기준 설치·확인 (S15P31A406-509)

ChatGPT(Codex)와 Claude는 **데스크톱 앱 설치 여부**로 확인합니다. 독립 `codex`·`claude` 명령이 없어도 앱이 설치되어 있으면 재사용하며, CLI 다운로드·설치·버전 검사를 요구하지 않습니다. ChatGPT는 `OpenAI.Codex` 앱 패키지, Claude는 앱 패키지 또는 공식 데스크톱 실행 파일로 확인합니다. URL 등록만 남은 상태는 앱 설치로 취급하지 않습니다.

1.1.5부터 ChatGPT가 없으면 `winget install --id 9PLM9XGG6VKS --exact --source msstore --no-upgrade`를 실행합니다. Microsoft Store 제품에 일반 WinGet 패키지의 `--scope user`·`--scope machine` 옵션을 강제하지 않습니다. 1.1.7부터 위 자동화 정책의 무인 설치·약관 동의 인수를 추가하며, 설치기는 종료를 기다린 뒤 앱을 다시 탐지합니다. 취소·실행 실패·재부팅 필요·미설치 상태에서 성공으로 진행하지 않습니다. Claude가 없으면 WinGet의 `Anthropic.Claude` 데스크톱 앱을 설치하고 재탐지합니다. 사내 PC 정책을 일괄 원인으로 표시하지 않고 실패한 동작을 안내합니다.

연결 설정은 앱이 읽는 GSCode 전용 사용자 설정에 준비합니다. ChatGPT의 `config.toml`에 전용 로컬 마켓·플러그인·MCP를, Claude Code 탭의 `.claude.json`·`.claude/settings.json`에 전용 MCP·마켓·플러그인을 선언합니다. 사용자가 실행한 설치기의 서버 주소로 GSCode 전용 연결을 자동 전환하고 백업·롤백·변경 계획 재검증을 유지합니다. 다른 AI 설정·인증·프로젝트·PLAN은 보존합니다. 설정 준비와 실제 인증 완료는 다릅니다. 앱이 열려 있으면 다시 시작하고 앱에서 플러그인 로딩·로그인·연결 동의를 완료합니다.

설치 확인 보고서 2에는 `codexDesktop`, `claudeDesktop`, `git`, `wsl`, `docker`가 있습니다. 포털은 보고서 1도 받아들이지만 이전 `codexCli`·`claudeCli` 상태로 앱 설치를 판단하지 않습니다. 새 도우미와 포털을 함께 반영해야 합니다. 설치 후 이미 열려 있던 포털은 새로고침하여 새 보고서 형식을 읽는 화면을 사용합니다. Codex 대화의 MCP 도구가 없을 때 사용하는 보완 호출은 앱 패키지에 포함된 엔진만 사용하며 설치 확인·앱 열기의 필수 조건이 아닙니다.

509는 470의 WSL2·Docker 변경을 병합한 상태로 검사합니다. 설치기는 WSL 버전·Windows 기능과 로컬 Docker Desktop WSL2 Linux 엔진까지 확인합니다. 포털은 AI 앱·Git·WSL2·Docker 설치 상태를 표시하며, 이전 도우미에 WSL 항목이 없으면 해당 항목만 미확인으로 표시합니다. 사용자 TOML의 들여쓰기·인용 키·주석·여러 줄 문자열·중첩 배열은 구분하여 보존하고, 자동 변경할 수 없는 GSCode 설정 표현은 기존 파일을 유지한 채 안내합니다.

검증은 `desktop_apps_test.ps1`, `desktop_settings_test.ps1`, `prerequisites_test.ps1` 및 `nsis_test.ps1 -MakensisPath <경로> -DesktopAppsOnly`를 사용합니다. 앱 재사용·미설치/CLI 없음·설치 인수·취소·실행 실패·재부팅·설치 후 재탐지와 설정 보존을 검사합니다. NSIS fixture에서는 실제 `ExecWait`에 전달하는 winget 실행 파일만 인수·종료 코드 기록기로 대체합니다. 실제 사용자 앱을 제거하거나 설치하지 않습니다. 실제 사내 PC의 Store 설치·로그인·조직 정책은 별도 QA입니다.

## 공통 Windows 설치 프로그램 (S15P31A406-412)

새 포털의 「GSCode 설치 프로그램 다운로드」는 로그인 후 `format=exe`로 공통 NSIS 설치기를 받습니다. 받은 `GSCode-Setup-<도우미 버전>.exe`를 실행하면 시작 화면에서 기존 GSCode 설치를 자동으로 확인합니다.

- 처음 설치: 유지관리 화면을 건너뛰고 설치 항목 선택으로 자동 이동합니다. Codex·Claude는 기본 선택이고 하나 이상 선택합니다. WSL2·Docker Desktop·Git·도우미는 필수입니다. 실제 프로그램 설치는 항목 선택 후 시작합니다.
- 기존 설치: 설치된 버전과 이 설치 파일의 버전을 보여 주고 「복구·업데이트」를 기본 선택합니다. 다음 화면에서 기존에 설정한 AI를 기본 선택하고 도구를 추가할 수 있습니다. 복구는 이 설치 파일의 버전을 적용하며 인터넷에서 최신 도우미를 자동 검색하지 않습니다.
  손상된 `bundle.json`은 실행 주소 등록으로 소유 위치를 확인할 수 있을 때 복구합니다. 읽을 수 있는 기존 설정이 다른 서버를 가리키면 아래 연결 전환 안내와 동의를 먼저 받습니다. 연결 등록 단계가 실패하면 AI 설정·도우미 파일·Windows 실행 주소·제거 목록을 설치 전 상태로 되돌립니다.
- 제거: 유지관리 화면에서 「GSCode 시작 도우미 제거」를 선택하고 확인하면 도구 설치 검사를 건너뛰고 도우미 파일과 등록만 제거합니다. 프로젝트·PLAN·AI 설정·인증과 Git·Codex·Claude·Docker는 유지합니다. Windows의 설치된 앱에서도 제거할 수 있습니다.

파일이 일부 없거나 손상된 설치는 유지관리 대상으로 취급합니다. 경로·실행 정책 등으로 설치 상태 자체를 확인하지 못하면 미설치로 처리하지 않습니다. 기존 도우미가 다른 서버를 가리키는 경우 사용자 동의 없이 연결 주소를 전환하지 않습니다.

이전 ZIP 설치에는 Windows의 제거 목록 항목이 없을 수 있습니다. 제거 시 이미 없는 등록은 완료로 취급하고, 실제로 남아 있거나 접근할 수 없는 등록만 실패로 표시합니다. 제거 목록부터 지운 뒤 실행 주소 등록을 지워 실패 후에도 소유 위치를 확인해 재시도할 수 있게 합니다.

이미 설치된 외부 프로그램은 재사용합니다. 1.1.7의 자동화 범위 외 설치·약관·관리자 승인·로그인은 사용자가 직접 진행합니다. 설치·복구가 끝나면 포털에서 설치 여부를 확인하고 기획할 AI를 드롭다운에서 고릅니다.

NSIS가 설치 항목·공식 설치 호출·진행·파일 배치·실행 주소 등록·제거를 관리합니다. PowerShell 런타임은 기획·MCP 실행에 계속 사용하며, 설치기의 OS 조회와 기존 AI 연결 설정에도 사용합니다. Codex CLI의 공식 설치 스크립트는 게시자 서명을 검증하고 검증한 릴리스를 지정해 호출합니다. 기존 `Install-GSCode.ps1` 전체를 감싸서 실행하는 방식은 아닙니다.

도우미 버전 원본은 `tools/start-launcher/launcher.json`입니다. 현재 NSIS 버전은 1.1.10이고, AI 플러그인 버전과 독립적으로 관리합니다. `bundle.json`의 `launcherVersion`·`version`과 설치 후 `installation.json`의 `launcherVersion`·`pluginVersion`·도구별 설치 기록을 구분합니다. 선택하지 않은 기존 AI나 사용자 작업 폴더·PLAN·프로젝트·AI 설정·인증은 제거하지 않습니다. 도우미 파일 교체·연결 설정 실패는 관리 파일을 이전 상태로 돌리며, 이미 설치한 외부 프로그램을 자동 제거하지 않습니다.

### WSL2·Docker 필수 준비 (1.1.0, S15P31A406-470)

1. WSL 2.1.5 이상과 VirtualMachinePlatform을 확인하고 필요할 때만 UAC 동의를 받아 공식 WSL 설치·업데이트를 실행합니다. `--no-distribution`을 사용하므로 Ubuntu를 자동 설치하지 않습니다. Windows 가상화 지원과 Docker Desktop의 지원 OS 조건이 필요합니다.
2. 기능을 새로 켜거나 재부팅 대기이면 설치 EXE와 선택한 AI 도구·설치 위치를 보관하고, 지금 Windows를 재시작할지 나중에 할지 묻습니다(1.1.6부터). 작업을 저장하고 「예」를 누르면 재부팅을 요청하며, 「아니요」나 무인 설치는 3010으로 멈춥니다. 같은 Windows 계정으로 다음 로그인하면 설치기가 한 번 열리고 기존 선택으로 항목 선택 화면부터 이어갑니다. WSL 준비 상태를 다시 확인한 뒤 다음 설치를 진행합니다. 권한 취소(1223)·다운로드 실패·조회 실패는 별도로 중단합니다.
3. Docker Desktop이 없으면 공식 WinGet `machine` 범위 설치를 실행합니다. 1.1.6부터 Docker 설치기를 열기 전에 재개 EXE·상태와 RunOnce 등록을 준비하므로 Docker의 「Close and restart」가 먼저 Windows를 재시작해도 다음 로그인에서 GSCode 설치기를 엽니다. 재개 준비에 실패하면 Docker 설치기를 열지 않습니다. 사용자가 이용 조건을 확인하고 Settings → General의 **Use the WSL 2 based engine**을 사용해 Linux 엔진을 시작합니다. 설치기가 설정이나 Docker context를 강제로 바꾸지 않습니다.
4. Desktop의 로컬 Linux 엔진과 실행 중인 `docker-desktop` WSL 배포판을 확인한 뒤 Git·AI 도구·연결 설정으로 넘어갑니다. 엔진 준비를 기다리는 동안에도 재개 등록을 유지하며 Windows 재시작이 필요하면 작업을 저장하고 재시작할 수 있습니다. 엔진 준비 완료나 명확한 설치 실패 시 해당 등록을 정리합니다. 원격 Docker나 Windows/Hyper-V 엔진만 실행된 상태는 통과하지 않습니다.

기존 WSL 배포판과 Docker 이미지·컨테이너·데이터는 유지합니다. WSL 준비 실패 시 AI 연결 설정이나 GSCode 실행 주소를 새로 쓰지 않습니다. NSIS 전체는 사용자 권한으로 실행하고 WSL 준비 자식 프로세스만 관리자 권한을 요청합니다. 호스트 JDK·Node.js·.NET 설치는 추가하지 않습니다. 아래 Docker 선택 안내는 이전 ZIP 설치에만 적용합니다.

재개 파일은 `%LOCALAPPDATA%\GSCode-SetupResume\GSCode-Setup.exe`와 `resume.json`에 보관합니다. 원본 다운로드를 삭제해도 보관한 EXE로 이어갑니다. 현재 사용자 `HKCU\Software\Microsoft\Windows\CurrentVersion\RunOnce`의 `GSCodeSetupResume` 값만 사용하며 관리자 계정의 시작 항목을 만들지 않습니다. 완료·제거 시 등록과 상태를 지우고, 실행 중 잠긴 EXE 캐시는 남을 수 있습니다. 재개 준비·등록 실패 시 자동 재부팅을 진행하지 않고 원본 설치 파일의 수동 재실행을 안내합니다. 조직 정책으로 로그인 자동 실행이 차단되면 원본 EXE를 직접 실행하세요.

자동 검증: `tests/wsl_runtime_test.ps1`은 OS 명령을 대체하고, `tests/setup_resume_test.ps1`은 재개 파일·선택 복원·체크섬·경로를 검사합니다. `tests/nsis_test.ps1`은 격리된 레지스트리·작업 폴더와 대체된 OS 설치 작업으로 실제 NSIS 실행을 검사하며 `-ResumeOnly`로 재부팅·재개 범위를 확인할 수 있습니다. 테스트의 RunOnce는 전용 테스트 키로 격리하며 실제 재부팅은 실행하지 않습니다. `-RealClients`는 이미 WSL2·Docker 엔진이 준비된 PC에서만 실행되며 테스트가 OS 환경을 설치하지 않습니다. 미설치 PC의 UAC·실제 재부팅 후 로그인 실행·Docker 공식 다운로드는 별도 수동 확인 대상입니다.
### 다른 서버로 연결 전환 (S15P31A406-486)

1.1.6의 첫 설치 보완: 외부 프로그램 설치가 끝나면 AI 연결 계획을 다시 조회한 뒤 백업을 시작합니다. AI 앱의 첫 실행이 만든 설정 파일을 설치 시작 때의 빈 상태와 비교해 중단하지 않도록 했습니다. 백업 직전 재조회 이후의 동시 변경 검사는 유지합니다. 일반 백업 실패에는 `BACKUP-<HRESULT>` 진단 코드를 붙여 파일 잠금·권한·설정 형식 오류를 구분할 수 있게 하며 파일 내용·경로·인증 값은 표시하지 않습니다. `setup_backup_test.ps1`과 `nsis_test.ps1 -FirstInstallOnly`가 실제 PowerShell 진입점의 빈 설정·파일 잠금·잘못된 JSON 비노출과 NSIS의 최초 설정 생성 후 설치·보존을 검사합니다.

WSL2·Docker 설치 흐름의 1.1.0에는 이 수정이 빠져 기존 운영 도우미를 로컬용 설치기로 복구할 때 차단됐다. 1.1.1에서 486의 연결 전환·설정 복구 수정을 반영했고, 1.1.2부터 사용자 요청에 따라 별도 서버 변경 확인창 없이 업데이트한다. 1.1.2는 로컬 포털 `gscode.localhost`의 설치 확인 응답도 허용한다.

설치·복구·업데이트와 무인 설치는 해당 설치 파일의 서버 설정으로 자동 전환합니다. 별도의 서버 변경 확인창은 띄우지 않고 기존·새 서버의 origin만 설치 진행 로그에 표시합니다. 전환 전 백업과 선택한 AI의 GSCode 전용 항목만 변경하는 범위는 유지합니다. 설정을 확인한 뒤 외부에서 내용이 바뀌면 다시 시작해야 합니다. 다른 설치·제거 창은 동시에 실행할 수 없습니다.

Codex의 `gscode-start`, Claude의 user 범위 `gscode-start-claude`라는 전용 이름만 대상으로 합니다. Claude MCP가 없어도 플러그인 `server_url`이 남아 있으면 전환 동의를 받습니다. 호스트는 정규화하고 MCP 경로는 대소문자를 구분합니다. URL만 있는 표준 HTTP MCP 설정을 지원하며 사용자 지정 헤더·명령·추가 옵션·인식하지 못한 TOML 표현은 자동 변경하지 않습니다. 기존 서버 불일치 검사는 일반 실행과 직접 ZIP 설치 경로에서 계속 유지합니다. 설치기가 백업한 전환 작업에서만 기존 전용 MCP 항목을 비우고 원래 등록 함수를 호출합니다. Claude의 플러그인 서버 설정과 전용 user MCP를 함께 갱신하며 선택하지 않은 AI는 변경하지 않습니다.

제거 후 남은 AI 설정도 같은 검사·동의를 거칩니다. 설치 위치와 같은 GSCode 마켓 경로가 삭제된 경우 NSIS가 manifest를 포함한 파일을 복원한 뒤 CLI 목록을 조회하므로 재설치를 막지 않습니다. `\\?\` 확장 경로 표기는 같은 경로로 비교합니다. 다른 위치의 마켓·다른 서버·사용자 설정을 임의로 삭제하거나 마켓 전체 목록을 초기화하지 않습니다. 다른 위치의 마켓이나 관계없는 마켓 손상은 해당 경로와 manifest 확인을 안내하고 중단합니다.

AI 앱을 완전히 종료하고 설치하세요. 설치 전 선택한 AI의 설정 파일·GSCode 플러그인 캐시·도우미의 준비/공개 CA 기록을 임시 백업하고, 두 번째 AI·설치 기록·Windows 등록 단계 실패도 백업으로 복원합니다. 인증 파일, 작업 폴더, 프로젝트와 PLAN은 변경하지 않습니다. 공유 설정은 GSCode 소유 키만 복구하며 설치 중 추가된 다른 MCP·사용자 값·빈 객체도 보존합니다. 관계없는 내용이 원래와 같으면 원본 바이트·주석·배치를 그대로 사용합니다. 새로 만든 관리 설정은 제거하되 CLI가 추가한 관계없는 메타데이터는 유지할 수 있습니다. 외부 프로그램 설치·사용자의 로그인은 되돌리지 않습니다. CLI 원문·인증 URL·토큰은 오류 화면에 출력하지 않고 직접 정의한 원인과 해결 행동만 표시합니다.

복원이 실패하면 실패 사실을 별도로 알리고 `%LOCALAPPDATA%\GSCode-Recovery`의 설치별 하위 폴더에 백업을 보존합니다. 이 백업에는 사용자 설정이 들어 있으므로 공유하거나 저장소에 올리지 않습니다. 담당자는 해당 `ai-backup`과 같은 버전 `Setup-Support.ps1 -Action RollbackConnection -Transaction <ai-backup 절대 경로>`로 재시도할 수 있습니다. 백업·설치 후 체크포인트를 모두 검증하고 복원 내용을 준비한 뒤 파일을 원자적으로 교체합니다. 누락·손상된 백업이나 파일 교체 실패로 기존 파일을 먼저 지우지 않습니다. GSCode 소유 항목 자체가 외부에서 변경되면 덮어쓰지 않고 자동 복원을 중단하며, NSIS도 도우미 파일을 유지해 AI가 참조하는 마켓 경로가 사라지지 않게 합니다. 이 경우에도 Windows 등록은 별도로 이전 값 복원을 시도합니다. 디스크 고장·강제 종료는 수동 복구가 필요할 수 있습니다.

검증은 `setup_connection_test.ps1 -PayloadPath <검증한 설치 묶음>`으로 실행합니다. `-RealClients`는 임시 CODEX_HOME·CLAUDE_CONFIG_DIR·플러그인 캐시에서 실제 CLI로 최초 설치, 같은 서버 재설치, 삭제된 동일 마켓 경로 복원, 로컬→운영 동의·취소, 제거 후 잔여 설정, 두 AI 각각/함께 선택, 후속 단계 실패 복원, 관계없는 설정·로그인·프로젝트·PLAN 보존을 확인합니다. `nsis_test.ps1`은 별도 테스트 레지스트리에서 파일·등록 롤백과 추가 확인 없는 자동 전환·실패 복원을 확인합니다. -ConnectionOnly로 이 변경의 3개 시나리오만 실행할 수 있습니다. 운영 설치기 배포·사용자 PC 설치·실제 OAuth 로그인을 수행하는 검사가 아닙니다.

### 설치 단계 확장 계약

NSIS는 화면·항목 선택·공식 외부 설치·파일/레지스트리 수명주기를 맡고 PowerShell은 AI 연결 검사·변경·복구를 맡습니다. 관리 설정을 변경하는 단계는 `ManagedStep` 매크로를 사용해 단계명·안전한 실패 안내·공통 실패 경로를 공유합니다. 현재 Codex·Claude 설정과 설치 기록 단계가 이 진입점을 사용합니다.

새 관리 설정이나 런타임 설치 단계를 추가할 때는 다음을 같은 변경에서 반영합니다.

1. `GSCode.SetupConnection.psm1`의 `Get-GSCodeSetupResources`에 고유 id, 소유 단계(client), 절대 경로, 형식, GSCode 소유 키를 선언합니다. JSON·TOML·dotenv 공유 설정은 키 단위이며, 전용 파일·디렉터리는 전체 소유로 선언합니다. 프로젝트·인증 파일은 등록하지 않습니다.
2. 새 서버 정보가 들어가는 설정은 `Get-GSCodeSetupConnection`의 전환 검사·진행 로그·fingerprint에도 포함합니다. 설치/업데이트 선택 → 전체 백업 완료 → 파일/관리 설정 변경 순서를 지킵니다.
3. 설정 적용 직전에 변경 여부를 확인하고 적용 성공·부분 실패 후 `Save-GSCodeSetupCheckpoint`로 실제 변경 상태를 기록합니다. 현재 `Setup-Support Configure`가 이 계약을 수행합니다. 체크포인트를 기록하지 못하면 추측해서 되돌리지 않고 현재 상태와 백업을 보존합니다.
4. 새 단계는 실패 시 `install_failed`로 연결합니다. 단계별 실패·복원 실패·재시도·관계없는 설정 동시 변경을 fixture에서 검증합니다. 상태 포맷은 `formatVersion`으로 구분하며 알 수 없는 버전은 변경 전에 거절합니다.

이 구조가 임의의 설치 작업을 자동으로 되돌려 주는 것은 아닙니다. 새 외부 프로그램·서비스·실행 중 프로세스는 각자의 검증·중단·보상 동작이 필요합니다. Git·AI CLI·Docker 같은 공식 외부 설치는 현재도 도우미 설정 트랜잭션 밖이며 자동 제거하지 않습니다. 앞으로 추가할 항목의 요구가 확정되면 그 항목을 이 계약에 연결해야 합니다.

`setup_state_test.ps1`은 플러그인만 남은 전환·URL 경로 대소문자·공유 설정의 동시 변경 보존·소유 항목 충돌·백업 누락/손상·파일 잠금에 의한 교체 실패·복원 재시도를 검사합니다. `nsis_test.ps1`의 recovery 경로도 fixture로 격리하며 자동 복원 실패 때 도우미 파일을 유지하는 분기를 검사합니다.

### 릴리스 CI

GitLab CI가 원본 ZIP 생성 → NSIS 빌드·검증 → 비공개 S3 발행을 수행합니다. master의 관련 변경은 자동, 일반 서비스 변경은 수동 launcher-build 버튼으로 실행합니다. 설치기 전용 버킷의 `launchers/production/<버전>/<원본 ZIP SHA-256>/`에 저장하고 서버는 자기 묶음에 맞는 EXE를 읽습니다. [설정·다운로드 흐름](../../../tools/start-launcher/ci/README.md)을 참고하세요. 운영 버킷(`gscode-launcher`)과 CI·서버 권한은 Terraform으로 적용했고(S15P31A406-450), 실제 업로드 확인과 코드 서명은 미완료입니다.

### 운영 주소 검증과 반영 순서

운영 포털은 `https://gscode.co.kr`, MCP는 같은 출처의 `/mcp`를 사용합니다. 설치기 CI의 `LAUNCHER_PORTAL_URL`·`LAUNCHER_MCP_URL`·`LAUNCHER_GITLAB_URL`과 서버의 `MCP_PORTAL_URL`·`MCP_RESOURCE_URL`·`GITLAB_BASE_URL`을 맞춥니다. 로컬용 설치기를 운영 설치기로 재사용하지 않습니다.

- 설치 확인: 운영 Origin을 보낸 실제 loopback GET은 200, 허용 헤더를 요청한 OPTIONS는 204입니다. 유사 도메인·HTTP 운영 주소·다른 포트·잘못된 Host·요청 ID는 거절하고 CORS 허용 헤더를 반환하지 않습니다.
- 기획 진행·취소: 설치기에 지정한 포털 출처만 허용합니다. 설치 확인의 localhost 허용 정책을 실행 권한으로 확대하지 않습니다. `readiness_test.ps1`은 운영 주소와 명시적 기본 포트 `:443`이 설정된 경우도 검사합니다. 브라우저가 보내는 Origin에서는 기본 포트가 생략됩니다.
- `local.gscode.co.kr:5173`의 운영 연결 개발 모드는 운영 포털과 다른 Origin입니다. 운영 인증 서버의 허용 목록과 도우미의 허용 목록은 별개이므로, 운영 설치기 E2E는 실제 운영 포털에서 수행합니다.
- master의 설치기 발행 완료 후 해당 서버의 다운로드를 확인합니다. 서버 ZIP과 설치기 원본 SHA-256이 달라지거나 S3 발행이 아직 끝나지 않으면 다운로드가 503이 됩니다. 같은 버전이라도 ZIP 내용이 바뀌면 새 설치기 발행이 필요합니다.
- 최신 Chrome은 운영 HTTPS 페이지에서 loopback에 연결할 때 별도의 로컬 네트워크 권한을 요구합니다. CORS 성공만으로 이 권한이 허용되지는 않습니다. 브라우저의 열기·로컬 연결을 허용하고, 이미 차단했다면 사이트 설정에서 해당 권한을 변경한 뒤 다시 검사합니다([Chrome 공식 문서](https://developer.chrome.com/docs/modern-web-guidance/guides/security/local-network-access)). 권한 승인·거절과 WSL 미설치 PC의 UAC·재부팅은 수동 E2E 확인 대상입니다.

### 로컬 설치기 빌드

NSIS 컴파일러가 필요합니다. 컴파일러는 공식 배포판 또는 Tauri 공식 빌드 도구 배포 저장소의 원본 미러에서 작업 폴더에 받아 사용하며 Tauri 프레임워크를 추가하지 않습니다. 현재 로컬 검증에는 NSIS 3.13을 사용했습니다.

```powershell
.\gradlew.bat :deployment:bootJar
powershell -NoProfile -File tools/start-launcher/build-installer.ps1 `
  -MakensisPath '<NSIS 컴파일러 경로>\makensis.exe' `
  -BackendJarPath 'deployment/backend/build/libs/deployment-0.0.1-SNAPSHOT.jar' `
  -ConfigPath '.env'
```

빌드는 `.env`의 공개 연결 설정 `MCP_PORTAL_URL`·`MCP_RESOURCE_URL`·`GITLAB_BASE_URL`만 읽습니다. 설치 대상 선택은 빌드 옵션에 넣지 않습니다. 백엔드 JAR에서 고정한 도우미 ZIP을 꺼내 같은 묶음으로 EXE를 만듭니다. 결과는 `deployment/backend/build/launcher-installer/GSCode-Setup.exe`와 `GSCode-Setup.json`이며 Git에 넣지 않습니다.

로컬은 `gscode.launcher.installer-path`로 EXE를 지정하며, 미지정 시 `LAUNCHER_S3_BUCKET`(미설정 환경은 `RULES_BUCKET`)의 S3에서 읽습니다. 완료 마커(S3), 환경 주소, 두 버전, 원본 ZIP·EXE 체크섬이 일치할 때만 인증된 API로 전달합니다. 파일 누락·설정 누락·불일치는 503입니다. 기존 ZIP API는 유지하며 실제 새 PC 설치·로그인과 코드 서명은 별도 검증이 필요합니다.

검사는 `tools/start-launcher/tests/setup_test.ps1`과 `nsis_test.ps1 -MakensisPath <경로>`로 실행합니다. 후자는 같은 NSIS 원본을 임시 폴더와 전용 테스트 레지스트리로 컴파일하고, 외부 설치·AI 설정만 fixture로 대체해 실제 설치·실패 복구·재설치·제거와 PLAN·프로젝트 보존을 확인합니다. 실제 사용자 gscode 프로토콜·AI 인증은 바꾸지 않습니다.

`setup_clients_test.ps1`은 실제 `Setup-Support.ps1 -Action Configure`를 새 PowerShell 프로세스에서 두 AI 각각 두 번 호출합니다. 공통 모듈을 전역으로 먼저 불러오지 않아도 설정이 완료되는지 검사하고 실제 CLI의 등록·기존 설정 보존을 확인합니다. Desktop·Claude 모듈은 필요한 Launcher 함수를 직접 import하며 자신이 정의한 API만 export합니다. 설정 실패 화면은 Codex·Claude·설치 정보 기록 등 실패한 단계를 표시하며 외부 CLI 원문은 노출하지 않습니다.

이미 Git·두 AI의 CLI와 데스크톱 앱이 설치된 Windows에서는 `nsis_test.ps1 -MakensisPath <경로> -RealClients`로 실제 NSIS와 실제 AI 설정까지 연결해 신규 설치·재설치·제거를 확인합니다. 실제 사용자 설정 대신 임시 `CODEX_HOME`·`CLAUDE_CONFIG_DIR`·플러그인 캐시와 테스트 레지스트리를 사용하며, 모든 지원 자식 프로세스가 해당 임시 경로인지 설정 함수 호출 전에 강제로 검증합니다. 이 모드는 외부 프로그램의 최초 설치나 로그인을 검증하지 않습니다.

Windows 대화형 세션에서는 `nsis_ui_test.ps1 -FixturePath <nsis_test가 출력한 임시 폴더>`로 자동 검사 후 신규 설치·복구 기본 선택·제거 확인과 완료 화면까지 실제 컨트롤을 조작해 검사합니다. 테스트가 시작한 fixture 프로세스만 대상으로 합니다.

아래 도구별 ZIP·CMD 절차는 이전 포털과 직접 설치의 호환 안내입니다. 새 공통 설치기의 선택은 NSIS에서 진행합니다.

포털에서 Codex 또는 Claude Code를 골라 기획·개발을 시작합니다. Git·저장소 검증·PLAN 보존은 공통이고, 앱 설치·플러그인·MCP 인증·질문 UI·실행 상태는 도구별로 분리합니다. Claude 경로는 Codex를 설치하거나 Codex 인증·app-server·설정에 의존하지 않습니다. [플러그인 구조](../02-architecture/guardrail-design.md#구조)를 따릅니다.

## Claude 처음 사용하기와 Docker 준비

1. 포털의 새 앱 만들기에서 **Claude Code**를 고르고 시작 도우미 ZIP을 받습니다.
2. Claude 전용 ZIP을 새 폴더에 풀고 **GSCode-Claude-설치하기.cmd**를 실행합니다. Codex 전용 ZIP에는 GSCode-Codex-설치하기.cmd만 들어 있습니다. 공통 설치 선택 창은 없습니다.
3. 다운로드 전에 포털에서 Docker 준비 여부를 고릅니다. Docker가 필요한 앱을 로컬 실행하려면 ‘Docker도 함께 준비하기’를 체크하고 받습니다. Docker 없이 기획을 시작할 수 있습니다.
4. 없는 Git·Claude Code CLI·Claude Desktop을 WinGet의 Git.Git·Anthropic.ClaudeCode·Anthropic.Claude 사용자 범위로 설치합니다. 이미 설치되어 있으면 재사용합니다. 설치와 로그인·연결 동의는 직접 진행합니다.
5. 포털에서 Docker를 선택해 받은 파일은 Docker.DockerDesktop 설치와 엔진 상태도 확인합니다. 회사 사용 정책·이용 조건·WSL·가상화·재시작 안내를 직접 완료해야 합니다. 자동 약관 동의·WSL 활성화·재부팅·컨텍스트 변경은 하지 않습니다. 엔진이 준비되지 않으면 완료로 표시하지 않고 재실행을 안내합니다. 앱 실행 자동화 자체는 #231의 별도 범위입니다.
6. 포털의 **Claude Code에서 기획 시작**을 누릅니다. Claude 전용 MCP 연결이 인증을 요구하면 공식 로그인 화면에서 동의합니다. Code 탭에서 폴더 열기를 확인하고 준비된 문구를 전송합니다.

Claude는 전용 marketplace와 MCP 이름 **gscode-start-claude**, 관리 복사본 `claude/plugins`, `ready-claude.json`, 별도 기획 폴더와 세션 키를 사용합니다. 다른 Claude marketplace·사용자 설정은 보존합니다. 로컬 공개 CA는 NODE_EXTRA_CA_CERTS로 CLI에 전달하고 작업 폴더의 `.claude/settings.local.json` env에 기존 값을 보존해 추가합니다. Codex의 CODEX_HOME/.env나 인증은 수정하지 않습니다. CLI의 MCP 연결 확인은 회사 규칙 조회를 대신하지 않으므로 기획 스킬에서 실제 get_rules 성공을 확인합니다.

공식 근거: [Claude 설치](https://code.claude.com/docs/en/setup), [Desktop 링크와 폴더 확인](https://support.claude.com/en/articles/14729294-open-claude-desktop-with-a-link), [MCP](https://code.claude.com/docs/en/mcp), [사용자 CA](https://code.claude.com/docs/en/network-config), [Docker Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/).

## Codex 처음 사용하기

1. 포털의 새 앱 만들기에서 ‘시작 도우미 다운로드’를 누릅니다. 포털 로그인이 필요합니다.
2. 방금 받은 ZIP을 새 폴더에 풀고 그 안의 GSCode-Codex-설치하기.cmd를 실행합니다. 포털 다운로드 파일명 끝의 8자리 내용 식별자로 이전 묶음과 구분합니다. 예전 압축 폴더의 설치 파일을 다시 실행하면 예전 동작이 그대로 나옵니다. Codex 데스크톱 앱·Codex CLI·Git이 없으면 도우미가 다운로드·설치하고 GSCode 설치를 이어 갑니다. 앱은 열린 Microsoft Store 화면에서 설치·동의를 진행합니다. 도우미의 한국어 대기창은 설치 완료를 자동 감지하며, 스토어를 다시 열거나 설치를 중단할 수 있습니다. 터미널에 영문 Store 약관 질문을 표시하지 않습니다. Git 설치·동의 화면이 나오면 진행합니다. 기존 설치는 재사용하며 지원 명령이 없는 오래된 Codex는 업데이트를 안내합니다.
3. 설치를 마치면 포털로 돌아가 앱 설명을 적고 ‘Codex에서 기획 시작’을 누릅니다. 브라우저의 프로그램 열기를 허용합니다.
4. Codex 로그인과 GSCode 연결 동의가 나오면 본인이 직접 진행합니다. 토큰을 복사하거나 입력하지 않습니다. Codex 데스크톱 앱에는 작업 폴더와 요청 문구가 준비됩니다. 문구를 전송하면 기획이 시작됩니다.
5. 기획만 저장 옵션을 고르면 프로젝트를 만들지 않습니다. 만들기를 선택해도 기획·회사 규칙 확인과 사용자의 생성 승인을 먼저 거칩니다.

## 프로젝트 생성 후

기획한 대화에서 “이어서 개발해 줘”라고 요청하면 시작한 프로젝트에서 개발을 이어갑니다. 현재 폴더가 해당 앱 저장소인지 확인하고, 이미 열려 있으면 같은 대화·폴더에서 기획서와 회사 규칙을 읽어 디자인·레이아웃 시안을 보여 줍니다. 시안을 한 번 승인받은 뒤 구현하며, 이미 승인한 시안이나 별도 구현 계획 승인은 다시 묻지 않습니다.

앱 저장소를 아직 열지 않았다면 사용자 Git 자격 증명으로 접근을 확인하고, 필요한 경우에만 회사 메일의 GitLab 초대 수락을 안내합니다. 개발 요청에 필요한 다운로드·기획서 전달·선택한 Codex 또는 Claude Code 열기를 이어서 진행합니다. 같은 범위의 동의나 포털 버튼 클릭을 다시 요구하지 않습니다. 개발 시안 승인 후 같은 범위의 구현·오류 수정·검사는 자율 진행합니다.

나중에 앱을 다시 열거나 현재 환경에서 직접 이어갈 수 없을 때는 **GSCode 포털 → 대시보드 → 해당 앱 → 내 앱 관리 → Codex에서 개발 이어가기**를 이용합니다. Claude는 **Claude Code에서 개발 이어가기**를 고릅니다. 저장소 안내의 실행 버튼으로 도우미가 앱 저장소를 열고 기획서를 전달합니다. 이 경우에만 확인된 포털 주소와 프로젝트 번호로 `/projects/<projectId>/repository`(Claude는 `?client=claude`) 링크를 안내하며, 포털 주소를 확인할 수 없으면 위 메뉴 경로를 안내합니다.

기획을 도우미에서 진행했다면 저장한 PLAN을 개발 폴더로 전달합니다. 기존 PLAN과 다르면 PLAN.imported-<내용 해시>.md로 보존하며 기존 파일을 덮어쓰지 않습니다. 원래 다른 위치에서 기획했다면 파일을 임의로 탐색하지 않고 직접 전달을 안내합니다.

Codex의 새 기획 폴더는 `workspaces/<요청 UUID>/<입력한 앱 설명>`, Claude의 새 기획 폴더는 `workspaces/claude/<요청 UUID>/<입력한 앱 설명>`이고, 두 도구의 새 개발 저장소는 `projects/project-<번호>/<확정한 프로젝트명>`입니다. UUID·번호는 상위 폴더에서 요청을 구분하고 Codex의 `path`와 Claude의 `folder`에 전달하는 경로 끝에는 앱 설명·프로젝트명을 사용합니다. 기획 시작 시에는 확정명이 아직 없으므로 입력 설명을 사용하며, 생성 후 개발 인계에는 실제 `create_project`·`get_project` 응답의 `name`을 `-ProjectName`으로 전달합니다. `Save-PlanHandoff.ps1`도 같은 이름을 기획서와 함께 보존합니다. 이름이 없는 구버전 호출은 검증한 저장소 URL의 저장소명을 사용합니다. Windows에서 쓸 수 없는 문자와 예약어는 치환하고 긴 이름은 60자 이내로 줄입니다.

기존 기획·개발 폴더와 재실행 경로는 유지하므로 열려 있는 대화나 수정 파일을 이동하지 않습니다. 이미 열린 UUID 대화의 표시명을 자동으로 바꾸지는 않습니다. 새 폴더를 여는 데 사용하는 공식 [Codex 딥 링크](https://learn.chatgpt.com/docs/reference/commands#chats)는 `path`로 작업 위치를 지정하며 별도의 프로젝트 표시명 인자는 문서화되어 있지 않습니다.

## 설치·연결 문제

기획 준비 중 모달을 닫아도 같은 작업의 상태 조회를 계속합니다. 요청 ID·포트·입력과 마지막 상태는 탭의 sessionStorage에 10분 이내 복원용으로 보관하며, 새로고침 뒤 기존 도우미에 다시 연결합니다. 복원은 새 기획 실행 요청을 보내지 않습니다. 브라우저 연결이 처음부터 없으면 60초, 한 번 연결된 뒤 끊기면 30초 후 해당 요청의 준비 프로세스를 정리합니다. 절전·탭 정지·느린 새로고침도 연결 끊김으로 판단될 수 있습니다.

‘준비 취소’는 동일한 loopback 서버의 `/check/<요청 ID>/cancel`에 본문 없는 POST를 보냅니다. Host·Origin·요청 ID를 검사하고, 저장한 PID·시작 시각이 이번 실행과 일치하는 프로세스만 자식 프로세스와 함께 종료합니다. 앱 열기 단계와 취소는 파일 잠금으로 직렬화하며 앱 열기를 이미 시작한 작업은 종료하지 않습니다. 종료 결과는 `cancelled` 상태로 확인합니다. 모달·새로고침 복원과 취소를 사용하려면 도우미도 이 변경이 포함된 버전으로 갱신해야 합니다.

Claude도 프로젝트명·PLAN 인계와 준비 상태 복원·취소에 같은 공통 처리를 사용합니다. `claude_test.ps1`은 명명된 기획 경로·기존 UUID 경로·공식 URI 전달과 mock 실행을, `repository_test.ps1`은 실제 인계 스크립트의 `-Client claude`·프로젝트명·PLAN 보존을 검사합니다. `cancellation_test.ps1`은 두 도구 각각의 취소·연결 끊김 시 다른 클라이언트 작업이 살아 있는지도 확인합니다. 포털 테스트는 두 도구의 새로고침 복원과 취소를 검사합니다. 이 검증은 격리된 폴더·가짜 실행기이며 실제 사용자 로그인이나 기존 대화 제목을 변경하지 않습니다.

- 포털에 ‘실행을 요청했어요’가 나와도 설치나 연결이 완료됐다는 뜻은 아닙니다. 열리지 않으면 설치 파일을 다시 실행합니다.
- 다운로드 401: 포털에 다시 로그인합니다. 503 ERR-PLUGIN-02: 서버의 MCP·GitLab 주소 설정을 담당자가 확인합니다.
- 기획·개발 대화는 Codex 데스크톱 앱에서 진행합니다. 앱이 없으면 Microsoft Store 공식 패키지(9PLM9XGG6VKS, OpenAI.Codex)로 설치합니다. CLI는 플러그인 설치·설정·MCP 연결 준비에만 사용합니다. 최초 설치 시 앱이 이미 실행 중이었다면 완전히 종료했다 다시 열어 새 설정을 적용합니다.
- Git은 공식 안내의 WinGet Git.Git(사용자 범위)로 준비합니다. WinGet이 없으면 공식 앱 설치 관리자 설치 화면을 열고 완료 후 이어갑니다.
- Codex CLI는 공식 PowerShell 설치 파일의 유효한 OpenAI 게시자 서명을 확인한 뒤 검증한 0.163.0을 설치합니다. 서명 확인·다운로드·설치에 실패하거나 취소되면 완료로 표시하지 않습니다. 설치 직후와 새 Codex 창에서 PATH를 다시 읽습니다.
- Codex가 오래되어 plugin add를 지원하지 않으면 업데이트 안내를 따릅니다. 확인한 CLI는 0.163.0이며 실제 지원 명령을 검사합니다.
- GitLab 접근은 초대 메일 안내 전에 플랫폼이 반환한 실제 Clone 주소에 사용자 Git 인증으로 `git ls-remote`만 실행해 확인합니다. 브라우저 로그인과 Git 인증은 구분하며, 성공하면 초대 안내를 생략합니다. 실패하면 인증 필요·권한 또는 주소 미확인·통신 오류에 따라 안내하고 초대 미수락으로 단정하지 않습니다. 접근 확인만 요청한 경우 Clone·파일 변경·도우미 실행·개발·배포 없이 결과와 안내만 전달합니다. 플랫폼 서비스 계정의 토큰은 사용하지 않습니다. 세부 기준은 [저장소 접근 확인](../../../development-guardrail/plugins/gscode/skills/gscode-plan/references/repository-access.md)을 따릅니다.
- Codex 기획이 열리기 전에 실제 MCP 도구 연결을 검사합니다. 저장된 OAuth 등록만으로 연결 성공을 판정하지 않습니다. 인증 만료는 브라우저 로그인·연결 동의를 한 번 진행하고 새 연결에서 다시 검사합니다. 취소·재인증 실패·서버 장애·필수 도구 누락이면 기획을 열지 않고 재시도 방법을 안내합니다.
- 회사 정책으로 실행·설치가 막히면 담당자에게 문의합니다. PC 전체 실행 정책이나 관리자 권한을 변경하지 않습니다.
- 다른 서버·다른 도우미가 같은 실행 주소를 사용하면 덮어쓰지 않고 중단합니다.
- 다른 OS는 ‘직접 설치·시작 안내’를 사용합니다.

## 개발·운영 계약

원본은 tools/start-launcher입니다. Gradle의 :deployment:launcherBundle이 Windows 도우미와 development-guardrail/plugins를 묶고 processResources로 서버 배포 파일에 포함합니다. 런타임 작업 폴더나 비밀 설정은 포함하지 않습니다.

운영 Docker 빌드도 두 원본 경로를 복사하며, Dockerfile.dockerignore는 설치 CMD·PowerShell 모듈·플러그인·빌드된 선택 화면만 허용합니다. :deployment:verifyLauncherBundle은 생성된 ZIP의 두 도구 설치 파일·마켓·플러그인·선택 화면 스크립트와 폰트를 검사하고, 누락되면 서버 jar 빌드를 실패시킵니다. 시작 도우미나 플러그인이 바뀌어도 배포 백엔드의 CI 검사·이미지 빌드·운영 릴리스가 실행됩니다(S15P31A406-214).

GUIDE-04는 지원 환경·플러그인 버전·다운로드 경로를, GUIDE-05는 ZIP과 X-Content-SHA256을 반환합니다. ZIP의 bundle.json에는 schemaVersion, version, portalUrl, mcpUrl, gitlabUrl, files(관리 파일 경로→SHA-256)가 있습니다. 서버의 MCP_PORTAL_URL, MCP_RESOURCE_URL, GITLAB_BASE_URL을 사용하며 요청 Host에서 서버 주소를 만들지 않습니다. 운영은 HTTPS, 로컬만 localhost/127.0.0.1 HTTP를 허용합니다.

시작 준비는 UseShellExecute=false·CreateNoWindow=true인 별도 프로세스로 수행합니다. 중간 터미널을 열었다 바로 닫는 방식은 사용하지 않습니다. 요청별 sessions/<요청>.status.json에는 preparing·checking·connecting·requested·failed 상태를 남기며 요청 문구나 인증 정보는 넣지 않습니다. 오류는 한국어 안내 창으로 표시합니다. 같은 요청도 작업 프로세스가 종료된 뒤에는 다시 실행할 수 있습니다.

처음 설치하거나 버전이 바뀐 실행은 플러그인·연결을 준비한 뒤 같은 실행에서 Codex 열기까지 진행합니다. 준비 함수 안에서는 이미 불러온 Desktop 모듈을 재사용합니다. 모듈을 강제로 다시 불러오면 호출 스크립트의 앱 실행 함수가 사라져 첫 실행만 실패하므로, 초기화가 필요한 상태와 준비가 끝난 상태를 모두 검증합니다.

플러그인 0.4.2부터 공식 app-server의 mcpServerStatus/list로 gscode-start의 도구를 실제 탐색합니다. 기획에 필요한 프로젝트·유사 앱·자료·템플릿·규칙·이름 확인·생성 도구가 모두 있어야 앱 열기를 요청합니다. 인증 만료일 때만 로그인 1회 후 새 연결에서 재검사하고, TLS·네트워크·서버 장애는 재로그인으로 우회하지 않습니다. 탐색은 제한 시간 안에 끝내며 외부 오류 원문·CLI stderr·인증 URL은 상태 파일이나 사용자 메시지에 기록하지 않습니다. 요청은 읽기 전용 도구 탐색이며 프로젝트 생성이나 LLM 실행을 하지 않습니다.

설치 위치는 %LOCALAPPDATA%/GSCode입니다. windows·plugins·bundle.json은 설치 관리 파일이고 workspaces·projects·handoffs·sessions는 사용자 작업 상태입니다. 설치 재실행 시 사용자 작업 폴더를 지우지 않습니다. HKCU/Software/Classes/gscode에 사용자 범위 실행 주소를 등록합니다. 설치 명령의 실행 정책은 해당 프로세스에만 적용하며 조직 정책은 유지합니다.

실행 주소의 PowerShell은 `%WINDIR%\System32\WindowsPowerShell\v1.0\powershell.exe`를 사용합니다. `Sysnative`는 32비트 NSIS가 내부에서 64비트 PowerShell을 호출할 때만 사용하고 영구 실행 주소에는 기록하지 않습니다. 64비트 브라우저·Windows 셸은 이 가상 경로를 사용할 수 없습니다. 설치 확인은 숨김 실행이므로 PowerShell 창이 보이지 않아도 정상이며, 검증 시 스크립트 직접 호출과 실제 `gscode://check` 실행을 구분합니다. NSIS 검사는 등록된 실행 파일이 64비트 검사 프로세스에서도 존재하는지 확인합니다.

로컬 E2E에서는 포털 호스트가 `localhost`, `127.0.0.1`, `gscode.localhost`이고 MCP 호스트가 `localhost` 또는 `127.0.0.1`인 경우에만 이미 설치된 mkcert 공개 CA와 기존 CA 묶음을 합쳐 도우미·Codex 프로세스의 CODEX_CA_CERTIFICATE에 적용합니다. 실제 MCP 검사와 재로그인도 같은 환경을 상속합니다. 앱은 셸 환경을 받지 않을 수 있어 공식 Codex dotenv(`CODEX_HOME/.env`, 기본 `%USERPROFILE%/.codex/.env`)의 CODEX_CA_CERTIFICATE 한 키도 설정합니다. 기존 공개 CA·다른 설정·주석은 보존하고, 중복 설정·없는 CA·개인키는 거절합니다. 앱용 CA 설정이 처음 생기거나 바뀐 실행은 성공으로 넘기지 않고 앱 완전 종료·재시작을 안내합니다. 운영 서버에는 이 설정을 쓰지 않으며 OS 신뢰 저장소·Windows 환경 변수·TLS 검증은 변경하지 않습니다. CLI 검사 성공과 앱 안 도구 사용 가능 여부는 구분하며 실제 앱에서 재시작·MCP 재연결·전체 왕복을 추가 확인합니다.

전용 마켓은 gscode-start, 플러그인은 gscode@gscode-start, 전용 MCP 연결은 gscode-start입니다. 기존 gscode 마켓과 다른 MCP 설정을 덮어쓰지 않습니다. Codex 공식 로컬 설정 API(config/batchWrite)로 새 플러그인을 활성화하고 기존 gscode@gscode 플러그인과 새 플러그인의 중복 MCP 연결을 비활성화하여 전용 연결을 사용합니다. 전용 MCP의 공개 URL도 같은 API로 등록하며, 설치 중 OAuth 대기를 시작할 수 있는 `codex mcp add`를 호출하지 않습니다. 이 GSCode 설정만 원자적으로 바꾸고 다른 플러그인·MCP·사용자 설정과 주석은 유지합니다. 인증 파일을 직접 읽지 않고 기획 실행의 연결 확인 단계에서 codex mcp login을 사용합니다.

앱 전달은 공식 codex://new?path=<절대 폴더>&prompt=<인코딩한 문구>를 사용합니다. 명시적인 GSCode 플러그인 언급과 도우미 root를 문구에 함께 전달하므로 이미 열린 앱에서도 환경 변수 없이 기획서를 인계할 수 있습니다. 문구는 자동 전송하지 않습니다.

실행 주소는 gscode://plan?requestId=<UUID>&idea=<인코딩한 1~500자>&saveOnly=true|false 또는 gscode://project?projectId=<양수>입니다. 최대 6000자이고 알려지지 않은 필드·중복 필드·실행 명령·로컬 경로·저장소 URL은 받지 않습니다. 도우미 실행 주소에는 인증 정보가 없습니다.

## 사용자 확인 흐름 (2026-10-28)

사용자 앱의 기본 로컬 실행 환경은 PC의 Node.js·npm과 fullstack용 JDK입니다. 버전은 앱의 `.nvmrc`·Gradle toolchain을 따르며 현재 템플릿은 Node.js 24·JDK 21입니다. 화면은 Node.js 개발 서버로, 백엔드는 JDK·Gradle Wrapper로 직접 실행하고 가능한 기능·코드 검사를 로컬에서 확인합니다. 정적 앱에 JDK·백엔드를 추가 요구하지 않습니다.

앱 전용 저장의 로컬 개발·시연은 Docker의 PostgreSQL 16과 앱별 영속 볼륨을 사용합니다. [로컬 개발용 DB와 배포용 DB](../../../development-guardrail/plugins/gscode/skills/gscode-plan/references/local-database.md)에 따라 같은 Flyway 구조와 로컬 전용 가상 시드를 준비하고, 조회·저장·새로고침·컨테이너 재시작 후 보존을 확인합니다. 개발 데이터·시드·실행 설정은 배포에서 격리하고 확인용·운영 DB에 자동 동기화하지 않습니다. 이 기준만으로 템플릿에 Compose 실행 코드가 이미 포함됐다고 판단하지 않습니다.

사용자 앱의 로컬 개발·검사는 Docker Desktop의 WSL2 Linux 엔진을 기본으로 합니다(2026-11-09 사용자 요청 반영). 개발 요청 범위에서 AI가 앱별 실행 구성을 준비하고 컨테이너와 가상 샘플데이터로 주요 기능을 직접 보여 줍니다. 호스트 Node.js·JDK를 필수로 요구하지 않고 설치·UAC·약관·보안 권한 문제는 기존 시작 도우미 절차를 따릅니다. 모의 API E2E·로컬 실제 저장·플랫폼 환경 연동은 각각 확인하고, 환경 장애로 수행하지 못한 항목은 원인과 함께 미확인으로 기록합니다. 상세 기준은 [로컬 실행·검사 범위](../../../development-guardrail/plugins/gscode/skills/gscode-plan/references/verification-scope.md#올리기-전에는-기존-코드-검사-따르기)를 따릅니다.

아이디어 → 기획 초안 → 데이터·보안 주의사항 한 문장과 생성 승인 → 저장소 생성 → 개발 단계 디자인·레이아웃 시안 승인 → 구현·검사 → 확인용 배포 승인·요청 → 확인용 화면 검토 → 공개 요청 승인·제출 순서입니다.

기능·자료·이름을 차례로 선택하는 설문이나 별도 구현 계획 승인을 기본으로 요구하지 않습니다. 기획서는 추정과 확인한 사실을 구분해 먼저 작성합니다. 디자인 확인은 저장소 생성 후 개발 대화에서 진행합니다. 같은 확인용 배포 동의는 commit·push·배포 요청을 포함합니다. 새 데이터·보안 영향이나 중대한 범위 변경 외에는 재승인받지 않습니다. 공개 요청과 승인자의 실제 공개 승인은 구분합니다.

아래 버전별 질문 UI 설명은 호환용 기능 이력입니다. 현재 기본 질문 순서는 이 절과 스킬의 defaultSequence를 따릅니다. 설치된 캐시·이미 열린 대화에 새 지침이 자동 적용됐다고 보지 않습니다.

## 설치 여부 확인 (S15P31A406-231)

### 기획 시작 진행 상태

기획 시작은 기본적으로 기존 `gscode://plan` 형식으로 실행합니다. 같은 모달·선택 도구의 설치 확인 응답에서 `supportsPlanProgress: true`가 검증된 경우에만 `progressPort`를 추가하고 상태를 조회합니다. 응답에 필드가 없거나 확인하지 못한 경우에는 미지원으로 취급해 기존 도우미의 실행을 막지 않습니다. 지원 정보는 도구 변경·모달 재진입 시 초기화하고 영구 저장하지 않습니다. 도우미 버전·업데이트 관리 전체 범위는 S15P31A406-412에서 다룹니다.

작업 프로세스를 시작하지 못하면 `startFailed` 상태로 실행 권한·재설치를 안내합니다. 상세 원인은 로컬 상태 파일의 `message`에만 보관하고 브라우저에는 보내지 않습니다. 실행된 작업 내부의 일반 실패(`failed`)와 구분하므로 존재하지 않는 안내창을 확인하라고 표시하지 않습니다.

저장된 OAuth 클라이언트가 유효하지 않아 `invalid_client`가 반환되면 로그인·연결 동의를 한 번 다시 요청하고 실제 도구 연결을 재검사합니다. 인증서·네트워크 오류에서는 재로그인을 반복하지 않습니다.

모달을 다시 열거나 완료·실패·시간 초과 뒤 재시도할 때는 새 연결 포트를 사용합니다. 포트가 이미 사용 중이면 기존 프로세스를 종료하지 않고 사용자 안내를 표시합니다. 같은 세션 작업이 살아 있으면 `busy` 상태로 열린 로그인·안내창 확인을 요청하고 조회를 종료하며, 기존 작업 상태는 덮어쓰지 않습니다.

진행 상태 지원이 확인된 기획 시작 버튼은 준비 중 중복 실행을 막고, 도우미의 실제 상태(설치 확인 → 플러그인 준비 → 연결 확인 → 필요 시 로그인·동의 대기 → 앱 열기 요청)를 같은 모달에 표시합니다. 앱 열기 요청은 기획 완료나 앱 화면 표시를 보장하지 않습니다. 일반 실패 상세는 도우미 안내창에 남기고 포털에는 고정된 재시도 안내만 표시합니다.

`gscode://plan`의 선택 인자 `progressPort`는 49152~65535만 허용합니다. loopback·Host·UUID를 검증하고 Origin은 설치된 bundle.json의 portalUrl과 정확히 일치해야 합니다. 설치 확인의 공통 운영·localhost 정책을 기획 실행·상태 조회·취소 권한에 적용하지 않습니다. 포트를 먼저 확보한 뒤 작업을 시작합니다. 상태 파일 경로는 도우미 내부에서 요청 UUID와 클라이언트로 결정합니다. 경로·명령·반환 주소는 URI로 받지 않습니다. 허용된 상태 코드와 시각만 보내며 오류 원문·사용자 입력·토큰은 보내지 않습니다. 성공 요청·실패 결과 전달 또는 최대 10분 경과 시 상태 서버를 종료합니다. 브라우저는 첫 응답을 60초, 이후 전체 준비를 최대 10분 기다립니다. 모달을 닫으면 브라우저의 조회만 중단하며 이미 시작한 앱 준비를 강제로 종료하지 않습니다. 구버전 도우미로도 기존 기획 실행은 가능하며, 진행 상태 표시를 사용하려면 설치 파일 갱신 후 설치 여부를 다시 확인합니다.

새 앱 만들기 모달은 상단의 접을 수 있는 「처음 사용하시나요?」 안내 다음에 기획 입력을 표시합니다. 설치 안내는 처음에는 펼쳐집니다. 도구 선택은 설치와 기획에 공통으로 적용됩니다.

「설치 여부 확인」 → 브라우저의 시작 도우미 열기 허용 → PowerShell 조회 → 같은 모달의 상태등 갱신 순서입니다. 결과 파일 선택·새 탭·페이지 이동은 없습니다. 최초 1회 시작 도우미 설치와 구버전 갱신은 필요합니다.

- `gscode://check?requestId=<UUID>&client=codex|claude&port=<49152~65535>`만 받습니다. 명령·경로·반환 URL은 받지 않습니다. 요청마다 브라우저가 UUID와 동적 포트 범위의 무작위 포트를 정합니다. 도우미가 없는 PC에서 웹페이지가 PowerShell을 직접 실행할 수는 없습니다.
- `Open-Uri.ps1`은 인증·AI 세션에 들어가지 않고 `GSCode.Readiness.psm1`에서 설치 여부를 조회합니다. 기존 도구는 `Get-AppxPackage`, `Get-Command -CommandType Application`, 정해진 경로의 `Test-Path`를 사용합니다. 1.1.3부터 WSL은 `wsl --version`과 Windows 기능 상태를 읽기 전용으로 조회합니다. 설치·설정 변경·AI 앱 실행은 하지 않습니다.
- 공통 설치 화면에는 Git·Codex·Claude·WSL2·Docker를 표시하고, 도구별 안내에는 선택한 AI·Git·WSL2·Docker를 표시합니다. AI 도구는 CLI와 데스크톱 앱을 모두 탐지해야 초록 「설치 확인」이며, 하나라도 없으면 빨강 「찾지 못함」, 결과가 불확실하면 회색입니다. WSL2는 설치기와 같은 `Get-GSCodeWslState`를 사용해 2.1.5 이상·VirtualMachinePlatform 활성 상태일 때만 설치 확인으로 표시합니다. 구버전·기능 미활성·미지원은 미준비, 조회 실패는 미확인입니다. WSL 결과가 없는 이전 도우미의 응답은 나머지 항목을 유지하고 WSL만 미확인으로 표시합니다. Git·Docker는 CLI 탐지이며, Docker 엔진·로그인·MCP 연결까지 확인하는 것은 아닙니다.
- 도우미는 IPv4 `127.0.0.1`에만 일회성 TCP listener를 열고 `/check/<UUID>`의 HTTP GET/OPTIONS만 처리합니다. Host는 정확히 `127.0.0.1:<port>`여야 합니다. 1.0.1부터 읽기 전용 설치 확인은 설치 출처·bundle.json과 무관한 공통 정책을 사용합니다(S15P31A406-486). 운영 포털 `https://gscode.co.kr`의 정확한 Origin과 HTTP/HTTPS `localhost`·`127.0.0.1`·`[::1]`의 임의 포트를 허용합니다. localhost 전체 허용은 PC에서 실행하는 다른 로컬 웹앱에도 설치 정보 조회를 허용하는 정책이며 AI 실행·설정 변경 권한은 주지 않습니다. 다른 출처·유사 호스트·null Origin·경로·중복 헤더·요청 본문·과도한 헤더를 거절합니다. 검증한 요청 Origin만 CORS 응답에 반영하고 `Vary: Origin`을 유지합니다. 와일드카드 바인딩·출처 허용·인증 쿠키를 사용하지 않습니다.
- 정상 GET 결과를 전송하면 listener를 종료합니다. 연결 요청이 없으면 최대 90초 후 종료합니다. 포트 충돌 시 다른 프로세스를 종료하거나 재사용하지 않습니다. URL ACL·방화벽 규칙·상주 서비스·새 프로토콜은 추가하지 않습니다. 취소·모달 닫기·도구 선택 변경 시 프론트 요청을 중단하고, 이미 실행된 도우미는 자체 만료 시 종료합니다.
- 프론트는 loopback의 고정 주소 형식만 조회하고 쿠키·리다이렉트를 사용하지 않습니다. 응답 크기·스키마·요청 ID·선택 도구·조회 시각을 검증한 뒤 상태를 갱신합니다. 결과에는 사용자명·경로·토큰·패키지 목록을 넣지 않으며 서버 업로드·결과 파일·로컬 저장소 저장을 하지 않습니다. 결과는 안내용이지 권한 승인 근거가 아닙니다.
- 브라우저/조직 정책에 따라 별도 로컬 연결 허용창이 표시될 수 있습니다. 이를 자동 허용하거나 보안 설정을 우회하지 않습니다. 미설치·구버전·열기 거절·로컬 연결 차단·포트 충돌·portal origin 불일치는 응답 없음으로 안내하고 재시도하게 합니다. 기존 방식과 달리 기본 브라우저·프로필을 맞추거나 결과 수신 탭으로 이동할 필요가 없습니다.
- 기존 도우미의 프로세스 범위 `ExecutionPolicy Bypass`, `HKCU` 실행 주소 등록, 미서명 스크립트 배포와 새 loopback 통신 허용은 멘토/보안 담당자 검토 대상입니다. 조직 정책·브라우저 권한·실행 정책을 변경하지 않습니다. [Chrome 로컬 네트워크 접근 정책](https://developer.chrome.com/docs/modern-web-guidance/guides/security/local-network-access)을 함께 확인합니다.
이 변경은 #231의 환경 확인 준비 작업입니다. 사용자 앱 실행·종료·재시작 및 템플릿 Docker Compose 지원까지 완료한 것으로 보지 않습니다.

### GitLab 계정 준비의 현재 범위

Git 설치 여부와 GitLab 계정·저장소 권한은 별개입니다. 현재 구현은 저장소 생성 시 소유자 이메일로 Developer 초대를 보내고, 저장소 안내 화면과 기획 스킬에서 초대 수락을 안내합니다. 도우미는 저장소 접근 실패 시 초대 수락·Git 로그인을 확인하도록 안내합니다. 최초 사용자의 GitLab 계정 발급·가입 방법을 안내하는 별도 흐름은 없습니다. 사내 SSO 제공·관리자 발급·자체 가입 중 실제 운영 방식을 멘토에게 확인한 뒤 계정 준비 안내를 정해야 하며, 설치 확인의 초록 상태를 계정 준비 완료로 표현하지 않습니다.

## 검사

- Windows PowerShell: prerequisites_test.ps1(도구 미설치·기존 설치·취소·서명·재탐지), tools/start-launcher/tests/launcher_test.ps1 (주소·인자·파일 보존), repository_test.ps1 (로컬 HTTP Git fixture로 실제 Clone·재실행·접근 실패).
- connection_test.ps1: 실제 격리 JSON-RPC 프로세스의 handshake·시간 초과·조기 종료·CA 환경 상속과 인증 만료→로그인 1회→재탐색, 로그인 취소·서버 장애·필수 도구 누락 거절을 검증합니다. session_test.ps1은 OAuth 전송과 OS 앱 실행만 대체하고 실제 기획 실행 진입점과 상태·URL 전달을 확인합니다.
- desktop_ca_test.ps1: 격리한 CODEX_HOME에서 앱용 dotenv CA 설정, 다른 설정·주석·기존 CA 보존, 중복·없는 경로·개인키 거절과 운영 서버 미변경을 검증합니다.
- 백엔드: ./gradlew :deployment:test. PluginApiTest가 build/test-artifacts/GSCode-Start-Windows.zip을 만들어 PowerShell 설치 묶음 검증에도 사용합니다. codex_setup_test.ps1은 격리한 CODEX_HOME에서 실제 CLI 설치·설정 API·재설치·다른 설정 보존을, session_test.ps1은 OS 앱 실행을 대체하여 실제 진입점의 폴더·문구·플러그인 언급 전달과 실제 작업 프로세스의 콘솔 미생성·종료 후 같은 요청 3회 재실행을 확인합니다.
- 프론트: NewAppGuideDialog·ManualPluginGuideDialog·ProjectRepositoryView·launcher·Dashboard 테스트, 타입·린트·빌드.
- 스킬: quick_validate.py와 기획·배포 계약 검사.

브라우저 실행 승인, 새로운 PC의 Codex 로그인, 실제 GSCode OAuth 동의, GitLab 초대 수락까지의 사용자 전체 흐름은 실제 사용자 환경에서 추가로 확인합니다. 자동 테스트 성공을 실제 설치·인증 완료로 보고하지 않습니다.

## 기획 미리보기 (플러그인 0.4.2)

디자인 단계의 HTML은 A/B/C 전환과 모두 보기를 지원합니다. 비교 요청에는 디자인 선택(3/5)을 유지합니다. “내 사이트 안에서 세 가지를 전환하게 만들어줘”처럼 실제 앱 구성을 명시하면 직접 입력한 디자인으로 기록하고, 하나를 다시 고르게 하지 않습니다. 여러 화면은 multi-view와 선택한 design_views로 기록하고 최종 미리보기에도 요청한 화면들만 전환할 수 있게 표시합니다. 상호작용하지 않는 정적 비교 미리보기는 모두 보기로 생성합니다. 디자인 답변은 프로젝트 생성 승인을 대신하지 않습니다. 이미 진행 중인 대화는 이전 스킬 지침을 기억할 수 있으므로 실제 질문 흐름은 갱신한 스킬을 읽은 대화에서 확인합니다.

## Codex 질문·연결 보완 (플러그인 0.4.3)

질문 흐름의 단일·복수·배타 선택을 기준으로 실제 제공된 도구 스키마에 맞춰 표시합니다. `request_user_input_async`가 있으면 단일 선택은 버튼으로 받으며 질문 창 제목은 짧은 질문 한 문장으로 씁니다. 긴 설명·기획 요약·번호 목록을 질문 창 제목에 넣지 않습니다. Plan 전용 질문 도구를 기본 모드에서 호출하거나, 도구 한도에 맞추려고 업무 선택지를 줄이지 않습니다. 질문 표시·추천·사전 선택은 동의가 아니므로 실제 답변이 오기 전에는 다음 질문·확정·생성을 진행하지 않습니다.

0.4.6은 단일·복수 선택을 질문 흐름의 `multiSelect`로 구분합니다. 복수인 기능·자료 종류 fallback·입력/업로드는 한 화면의 체크박스에서 여러 값을 고르고 한 번 완료합니다. 단일은 기존 단일 질문 도구 또는 선택 화면의 라디오로 한 값만 받습니다. Vue 3·x- 컴포넌트·npm Pretendard로 빌드한 정적 화면을 플러그인에 포함하며 별도 설치는 필요하지 않습니다. 이 화면은 Codex 기본 질문창의 확장이 아니라 별도 웹 화면입니다. 0.4.7은 공통 컴포넌트 스타일과 카드 전체 클릭을 포함하며, 후속 조회에 시작 결과의 `sessionRoot`를 그대로 넘겨 Windows와 Codex 샌드박스의 TEMP 차이를 처리합니다. 0.4.8은 배타 항목이 없는 질문의 `exclusive`도 항상 배열로 직렬화하며, 화면은 이전 도우미의 null·빈 객체 응답도 빈 배열로 처리합니다. 실제 Windows PowerShell HTTP 응답의 배열 타입과 배포 JS의 클릭·저장을 함께 검증합니다.

`scripts/selection-ui.ps1`은 선택할 동안만 127.0.0.1의 임시 포트에서 화면을 제공하고, 무작위 세션 경로·동일 Origin 제출만 허용합니다. 완료·취소·최대 10분 만료 시 종료하며 관리자 권한·고정 포트·DB·외부 전송을 쓰지 않습니다. 대화는 `Wait`로 40초 이내씩 결과를 기다리고 실제 완료된 배열 전체를 반영합니다. 완료 전 체크 조작은 기획 확정이나 생성 동의가 아닙니다. 브라우저 도구가 없으면 선택 화면 링크를 안내합니다. 프론트 원본 변경 후 `deployment/frontend`의 `npm run build:planning-selector`로 플러그인 자원을 함께 갱신합니다.

도우미의 도구 탐색이 성공했어도 실행 중인 Codex 대화에는 GSCode 도구가 노출되지 않을 수 있습니다. 이때 `windows/Call-Mcp.ps1`이 묶음 체크섬과 등록 서버 주소를 확인하고, 기존 OAuth로 공식 app-server의 `mcpServer/tool/call`을 호출합니다. 현재 작업 폴더 안의 UTF-8 JSON 객체로 인자를 전달하며 허용된 기획 도구만 사용할 수 있습니다. `create_project`는 기획 요약과 실제 사용자 동의 뒤에만 `-CreationApproved`로 호출하며, 결과가 불확실하면 자동 재호출하지 않습니다. 임시 API 컨텍스트만 만들고 LLM이나 새 에이전트는 실행하지 않습니다. 토큰 파일을 직접 읽거나 CLI 오류 원문을 출력하지 않습니다.

`mcp_tool_test.ps1`은 격리된 실제 JSON-RPC 자식 프로세스·한글 인자·서버 주소 일치·생성 승인·입력 파일 경계·오류 비노출을 확인합니다. 실제 계정의 규칙 읽기까지 따로 확인하고, 실제 AI의 UI 표시·선택·생성은 [수동 시나리오](../../../development-guardrail/tests/gscode-plan/tests/agent-planning-ux.md)로 검증합니다. 설치·스킬 캐시가 갱신돼도 기존 대화에 읽힌 지침은 자동 교체됐다고 보지 않습니다.


## 도구 선택과 호환성 (0.5.0)

기존 URI는 계속 Codex로 해석합니다. 선택 필드 `client=claude`를 붙이면 Claude로 실행하며 codex·claude 이외 값이나 중복 필드는 거절합니다. 두 도구는 실행기와 잠금·상태 파일을 공유하지 않습니다. 동일 요청 UUID라도 Claude 기획은 workspaces/claude 아래에 별도로 보존합니다. 기존 기획 폴더와 파일은 이동하지 않습니다.

검증: `claude_test.ps1`은 URI·MCP 상태·OAuth 재확인·공식 링크·CLI 한글 인자·플러그인/설정 보존을, `claude_prerequisites_test.ps1`은 도구별 설치 분기와 Docker 준비/취소를 격리 검증합니다. 기존 Codex 설치·실행 테스트도 함께 유지합니다. 실제 새 PC에서의 설치·WSL·로그인·폴더 확인은 사용자 수동 검증 항목입니다.


## 도구별 다운로드 (0.5.1)

포털은 선택한 도구에 따라 `client=claude` 또는 `client=codex`로 별도 ZIP을 요청합니다. 파일명은 GSCode-Start-Claude-Windows-<내용 해시>.zip / GSCode-Start-Codex-Windows-<내용 해시>.zip이며, 압축 안에는 해당 도구의 CMD 하나만 있습니다. Docker 준비는 포털의 체크값 `includeDocker`로 전달되어 bundle.json에 보존됩니다. 설치 파일을 실행한 뒤 도구나 Docker를 다시 고르는 Windows 선택 창은 띄우지 않습니다. 기존 공통 다운로드 주소는 Codex용으로 호환하며 새 다운로드는 도구를 명시합니다. 이전 0.5.0 압축 폴더는 그대로이므로 새 파일을 받아 새 폴더에 풉니다.


## Claude가 열리지 않고 연결 동의를 기다릴 때 (0.5.2)

시작 도우미는 연결이 준비된 뒤 Claude의 입력창에 시작 문구를 전달합니다. 클립보드 자동 복사 방식은 아닙니다. 0.5.1까지 숨은 프로세스로 실행한 `claude mcp login`이 headless 인증 URL 입력 모드로 전환되면 사용자가 입력 요청을 볼 수 없어 앱 실행 전 시간 초과가 났습니다. 0.5.2는 인증 명령만 공식 CLI 창을 표시해 실행합니다. 열린 브라우저에서 회사 로그인·GSCode 연결 동의를 직접 진행하고, CLI가 URL 입력을 요구하면 공식 안내대로 완료합니다. 종료 후 실제 MCP 연결을 다시 확인하며 취소·실패·5분 만료 시 앱을 열지 않습니다. 인증 URL·코드·토큰은 도우미 로그·상태 JSON에 저장하지 않습니다. 일반 설치·조회 명령은 기존처럼 출력을 격리합니다. Windows CLI의 `√ Connected`와 `✓ Connected`, 기호 없는 `Connected`를 모두 정상 연결로 판정합니다. `Not Connected`는 정상으로 보지 않습니다.

[Claude 공식 CLI 인증 안내](https://code.claude.com/docs/en/mcp#authenticate-from-the-command-line).


## Codex 복수 선택이 채팅 입력으로 돌아갈 때 (0.5.3)

선택 화면 준비 시 임시 JSON을 Move/Replace하던 방식이 쓰기만 허용된 작업 폴더에서 Access denied로 실패할 수 있었다. 0.5.3은 같은 파일에 배타 잠금을 걸어 상태와 답변을 쓰고, 읽기와 겹치면 최대 2초 재시도해 부분 JSON을 읽지 않는다. 파일 이름 변경·삭제 권한을 추가하지 않는다. Codex 어댑터는 권한 오류를 도구 없음으로 보지 않고 허용된 작업 위치와 필요한 실행 승인을 확인한다. 이는 당시 임시 선택 페이지의 수정 이력이다. 현재 사용자 흐름에서는 별도 선택 페이지를 사용하지 않고 채팅 UI의 누적 선택으로 처리한다.
### 기획서·진행 안내·선택 질문 기준

기획서는 비개발자가 검토할 목적·기능·자료·확인 사항을 짧은 표로 작성한다. 규칙 원문·목록·버전과 구현 메타데이터는 사용자 기획서에서 제외하고 필요한 최소 기술 기록만 분리한다. 진행 안내도 업무 동작과 확인한 결과·미확인 사항으로 설명한다. 앱이 자동 표시하는 도구 실행 카드는 스킬의 문장 규칙과 별개다.

선택 질문은 채팅 질문 UI를 실제로 호출한다. 0.5.16부터 복수 선택은 동봉된 `gscode-choice.select_multiple` MCP를 우선 사용한다. MCP·호스트 모두 복수 선택을 지원하지 않으면 항목 선택 후 추가 선택/선택 완료/선택 수정으로 누적한다. 별도 선택 페이지·HTTP 서버는 사용하지 않는다. 질문 도구 자체가 없으면 제한을 알리고 미확정으로 기다린다. 문의·진단은 수정·재시작·재배포를 새로 승인하지 않으며, 관리자 문의 전에 반드시 수정·재시도하는 단계를 추가하지 않는다.

## 복수 선택 MCP 배포 (0.5.16)

- 기존 기획·배포 흐름의 선택 UI 보완이며 별도 업무 API·승인 절차를 추가하지 않는다.
- `plugins/gscode/mcp/choice-server.ps1`과 `mcp.json`·`.mcp.json`을 시작 도우미 묶음에 포함한다. Windows PowerShell 5.1 기본 실행 환경을 사용하며 외부 패키지 설치가 없다.
- Codex는 플러그인의 stdio 서버를 로드한다. Claude 설치 시 원격 `gscode` 항목만 제외하고 로컬 `gscode-choice` 항목은 보존한다. 현업자가 별도 `mcp add` 명령을 실행할 필요는 없다.
- 질문과 `{id, label}` 후보 2~50개를 받아 호스트에 MCP form elicitation을 요청한다. 표시 이름을 실제 ID로 매핑해 반환하며 취소·거절·유효하지 않은 응답·미지원은 선택 완료로 처리하지 않는다. 이름이 같은 부서는 부서 경로 등으로 구분한다.
- 파일 저장·외부 통신·로컬 HTTP·브라우저 페이지·플랫폼 변경은 수행하지 않는다. 자료 원문·토큰·대화 전체를 질문에 전달하지 않는다. 공개 대상 선택은 공개 요청 최종 동의를 대신하지 않는다.
- 업데이트 후 도구가 보이지 않는 기존 채팅은 앱 재실행 후 확인한다. 서버 등록과 실제 UI 표시는 별도로 검증하며 호스트 미지원 시 채팅 누적 선택으로 돌아간다.
- 개발 검증: `python development-guardrail/tests/gscode-plan/test_choice_mcp.py`, `:deployment:verifyLauncherBundle`, `PluginBundleTest`, 시작 도우미 `claude_test.ps1`.
