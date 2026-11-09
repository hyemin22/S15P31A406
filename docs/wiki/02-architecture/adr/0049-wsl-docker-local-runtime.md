# 0049. C# Tray를 철회하고 기존 도우미와 Docker Desktop·WSL2를 사용한다

- 상태: 사용자 요청으로 구현, MR·팀 검토 전
- 날짜: 2026-11-04
- 관련: S15P31A406-470, S15P31A406-461·463, ADR 0027·0042·0045

## 배경과 결정

별도 C#/.NET Tray 플랫폼은 설치·프로세스·IPC·런타임 관리의 부담이 크다는 검토에 따라 철회한다. 브라우저의 `gscode://` 요청은 기존 PowerShell 시작 도우미로 처리하고, 개발 환경은 Docker Desktop의 WSL2 Linux 엔진을 사용한다. 이번 변경은 환경 준비까지이며 새로운 상주 서버나 런타임 관리 API를 추가하지 않는다.

공통 NSIS 1.1.0은 WSL2 → Docker Desktop → Git → 선택한 Codex·Claude → 기존 연결 설정 순서로 준비한다. WSL2와 Docker Desktop은 필수다. JDK·Node.js를 호스트에 새로 설치하거나 .NET을 요구하지 않는다. 기존에 설치된 .NET SDK 등 외부 프로그램은 자동 제거하지 않는다.

## 사용자 앱의 로컬 개발 기준 보완 (2026-11-09)

사용자 요청에 따라 앱의 로컬 개발·기능 시연·검사에도 Docker Desktop의 WSL2 Linux 엔진을 기본으로 적용한다. 스킬·공통 및 템플릿 AGENTS·README에 남은 호스트 Node.js/JDK 직접 실행 기본값과 Docker 비사용 지침을 이 기준으로 대체한다. 앱 전용 저장은 PostgreSQL 16과 앱별 영속 볼륨을 사용하고 로컬 전용 가상 샘플데이터로 조회·저장·재시작 후 보존을 확인한다.

개발 요청 범위에서 앱별 로컬 실행 구성과 컨테이너 기동을 진행하며, 데이터 삭제·공유 인프라 변경·OS 권한 조치는 기존 확인 절차를 따른다. 이번 보완은 에이전트 지침의 정합성을 맞춘 것이고, 표준 템플릿의 공통 Compose 실행 구성은 아직 포함하지 않는다. 각 앱에서 실제 준비한 실행 파일과 명령을 확인해야 한다. Playwright 모의 API E2E는 유지하며 이를 로컬 실제 저장 검증으로 대신하지 않는다.

## 설치·재실행 계약

- 기존 WSL 2.1.5 이상과 VirtualMachinePlatform 기능을 확인한다. 준비된 환경은 재사용한다.
- 필요할 때만 고정된 WSL 준비 스크립트를 UAC로 실행한다. 공식 `wsl --install --no-distribution --web-download`와 `wsl --update --web-download`를 사용한다. Ubuntu 등 사용자 배포판은 자동 생성하지 않는다.
- WSL 기능을 새로 켜거나 재부팅 대기 상태이면 3010으로 멈춘다. 1.1.6부터 사용자 요청(2026-11-05)에 따라 설치 EXE·설치 위치·선택한 AI 도구를 사용자별 재개 캐시에 보관하고 HKCU RunOnce에 한 번 등록한다. 설치기에서 지금 재부팅할지 나중에 할지 선택하며, 같은 계정으로 다음 로그인하면 보관한 설치기를 열어 항목 선택과 준비 상태 재검사부터 이어간다. 강제·무인 재부팅은 하지 않는다. 상태 조회 실패나 다운로드 실패는 재부팅 필요로 오인하지 않는다.
- 재개 캐시는 `%LOCALAPPDATA%\GSCode-SetupResume`이며 EXE의 SHA-256과 상태 형식을 검사한다. 연결 폴더·잘못된 AI 선택·상대 설치 경로·260자를 넘는 RunOnce 명령은 거절한다. 등록·보관 실패 시 재부팅을 실행하지 않고 수동 재실행을 안내한다. 완료·제거 시 GSCode의 RunOnce 값과 재개 상태를 지우고, 실행 중 잠긴 EXE 캐시는 남을 수 있다. 다른 자동 실행 항목은 수정하지 않는다.
- WSL 준비 작업은 시스템 범위 mutex로 중복 실행을 막는다. NSIS 본체와 AI 설정은 사용자 권한을 유지한다.
- Docker Desktop은 공식 WinGet 패키지가 제공하는 `machine` 범위로 설치한다(1.1.5, S15P31A406-470). `user` 필터는 해당 설치기를 제외해 최초 설치가 `0x8A150010`으로 실패하므로 사용하지 않는다. `--override "install --backend=wsl-2 --no-windows-containers"`로 기본 인수의 `--accept-license`를 제외하며, 필요한 UAC와 이용 조건은 사용자가 직접 확인한다. 기존 앱은 재사용하며 Docker 설정·context를 강제 변경하지 않는다.
- 1.1.6부터 Docker 공식 설치기를 실행하기 전에 재개를 등록해 「Close and restart」가 NSIS의 종료 코드 처리보다 먼저 Windows를 재시작하는 경우도 이어간다. 보관·등록 실패 시 Docker 설치를 시작하지 않으며, 외부 설치기가 이미 재부팅을 시작한 1641과 WinGet의 `INSTALL_REBOOT_INITIATED`는 추가 재부팅 요청 없이 등록을 유지한다. 3010과 WinGet의 `INSTALL_REBOOT_REQUIRED_TO_FINISH`·`INSTALL_REBOOT_REQUIRED_FOR_INSTALL`은 재부팅 선택으로 보낸다. HRESULT의 부호 있는 값·없는 값을 모두 처리한다. Docker 엔진 대기 중에도 등록을 유지하고 준비 완료·설치 실패 시 정리한다. 코드 값은 [WinGet 공식 반환 코드](https://github.com/microsoft/winget-cli/blob/master/doc/windows/package-manager/winget/returnCodes.md)를 따른다.
- 설치 완료 판정은 Desktop의 WSL2 설정이 꺼져 있지 않은지 확인하고, 포함된 CLI로 고정된 로컬 `dockerDesktopLinuxEngine` named pipe에 접속해 Linux 엔진인지 확인하며, `docker-desktop` WSL 배포판이 실행 중인지 확인한다. 원격 context나 Windows/Hyper-V 엔진을 준비 완료로 처리하지 않는다.
- 필수 환경이 준비되기 전에는 도우미 파일·Windows 실행 주소·AI 연결 설정을 바꾸지 않는다. 외부 프로그램 설치는 되돌리지 않으며 WSL 배포판·Docker 데이터·프로젝트를 삭제하지 않는다.
- 1.1.2부터 설치·업데이트 선택을 기준으로 해당 설치 파일의 서버 설정을 자동 적용한다. 서버 변경 확인창을 추가하지 않으며, 선택한 AI의 GSCode 연결 백업·복구와 외부 변경 감지는 유지한다.
- 읽기 전용 설치 확인은 로컬 E2E 포털 `gscode.localhost`도 명시적으로 허용한다. 유사 호스트는 거절하며 기획 실행·진행 조회·취소는 기존의 설치 서버 검증을 유지한다.
- 1.1.3부터 웹 설치 확인에도 WSL2를 노출한다. 설치기와 같은 버전·Windows 기능 검사로 준비 여부를 판단하고, 이전 도우미 응답에 WSL 필드가 없으면 미확인으로 처리한다.

## 범위와 검증 한계

1.1.10은 Windows 기본 WSL 부트스트랩을 콘솔 없는 출력 캡처로 실행하면 설치를 시작하지 않고 1로 끝나는 실제 VM 실패를 수정한다. 설치·업데이트는 숨긴 실제 콘솔을 제공하고 조회 명령만 출력을 캡처한다. 초기 준비의 네 번 PowerShell 호출은 한 `Preflight` 호출로 합치되 파일 체크섬·기존 연결·사용자 정보 검사와 실패 중단을 유지한다. [Microsoft의 WSL 준비 스크립트](https://github.com/microsoft/WindowsDeveloperConfig/blob/main/src/windows-dev-config/steps/wsl.ps1)도 부트스트랩 설치에 실제 콘솔이 필요함을 명시한다.

1.1.9(2026-11-05, 사용자 요청)은 WSL 3010에서 바로 멈추지 않고 재개를 등록한 뒤 Docker 설치까지 진행한다. Docker 설치는 WinGet `--silent`와 공식 `install --quiet`를 사용해 설치기의 재시작 버튼을 생략하며 약관 자동 동의는 전달하지 않는다. WSL·Docker가 요구한 재부팅을 Docker 설치 시도 후 한 번 안내하고, 엔진 검사는 재부팅 뒤 수행한다. 외부 설치기의 설치 전 재부팅 요구·재부팅 시작과 실패·취소는 기존대로 구분한다. Windows가 설치 전 재부팅을 강제하는 환경까지 총 한 번을 보장하지 않는다. 공식 옵션의 의미는 [Docker Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/#installer-flags)를 따른다.

1.1.7(2026-11-05, 사용자 요청)은 Docker 실행 후 로컬 WSL2 Linux 엔진을 최대 5분 자동 확인해 준비 완료 시 계속한다. WinGet 준비도 자동 재탐지하며 정상 흐름의 수동 확인창을 없앤다. Git은 사용자 범위 무인 설치로 기본 옵션을 적용한다. 로그인 다운로드의 단기 설정 티켓으로 받은 이름·이메일은 GSCode 저장소의 로컬 Git 작성자 설정에 사용하고 전역 설정·직접 지정한 작성자를 보존한다. 전달·검증 계약은 [시작 도우미 문서](../../03-conventions/start-launcher.md)를 따른다.

Windows PowerShell 5.1을 유지한다. Windows의 가상화 설정·관리자 권한·지원 OS·인터넷 연결과 Docker Desktop의 회사 사용 조건은 필요하다. Docker의 Windows 지원 조건을 만족하지 못하는 PC는 준비 완료로 처리하지 않는다.

PGlite JDBC 호환성 검증은 선택 도구로 보존한다. Docker 컨테이너의 구체적인 앱 런타임·DB 구성은 표준 템플릿과 별도 후속 작업을 따른다. 운영 PostgreSQL과 플랫폼 스키마는 변경하지 않는다.

자동 검증은 OS 설치·다운로드를 대체한 WSL/Docker 단위 검사, 재개 캐시·체크섬·경로 검사, 실제 NSIS의 격리 설치·재부팅 반환·재개·실패·복구·제거 검사로 수행한다. RunOnce는 테스트 전용 레지스트리로 격리하고 실제 재부팅은 실행하지 않는다. 미설치 Windows의 UAC·기능 활성화·실제 재부팅 뒤 로그인 실행·Docker 공식 설치는 별도 수동 검증이 필요하다.

로그인 후 일회성 실행과 명령 길이 제한은 [Windows RunOnce 계약](https://learn.microsoft.com/en-us/windows/win32/setupapi/run-and-runonce-registry-keys)을 따른다. 조직 정책이나 안전 모드 등으로 자동 실행이 차단되면 내려받은 설치 파일을 직접 실행한다.

공식 근거: [WSL 설치](https://learn.microsoft.com/en-us/windows/wsl/install), [WSL 명령](https://learn.microsoft.com/en-us/windows/wsl/basic-commands), [Docker Desktop Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/), [Docker WSL2 백엔드](https://docs.docker.com/desktop/features/wsl/).
