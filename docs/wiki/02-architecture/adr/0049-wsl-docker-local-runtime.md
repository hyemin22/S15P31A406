# 0049. C# Tray를 철회하고 기존 도우미와 Docker Desktop·WSL2를 사용한다

- 상태: 사용자 요청으로 구현, MR·팀 검토 전
- 날짜: 2026-11-04
- 관련: S15P31A406-470, S15P31A406-461·463, ADR 0027·0042·0045

## 배경과 결정

별도 C#/.NET Tray 플랫폼은 설치·프로세스·IPC·런타임 관리의 부담이 크다는 검토에 따라 철회한다. 브라우저의 `gscode://` 요청은 기존 PowerShell 시작 도우미로 처리하고, 개발 환경은 Docker Desktop의 WSL2 Linux 엔진을 사용한다. 이번 변경은 환경 준비까지이며 새로운 상주 서버나 런타임 관리 API를 추가하지 않는다.

공통 NSIS 1.1.0은 WSL2 → Docker Desktop → Git → 선택한 Codex·Claude → 기존 연결 설정 순서로 준비한다. WSL2와 Docker Desktop은 필수다. JDK·Node.js를 호스트에 새로 설치하거나 .NET을 요구하지 않는다. 기존에 설치된 .NET SDK 등 외부 프로그램은 자동 제거하지 않는다.

## 설치·재실행 계약

- 기존 WSL 2.1.5 이상과 VirtualMachinePlatform 기능을 확인한다. 준비된 환경은 재사용한다.
- 필요할 때만 고정된 WSL 준비 스크립트를 UAC로 실행한다. 공식 `wsl --install --no-distribution --web-download`와 `wsl --update --web-download`를 사용한다. Ubuntu 등 사용자 배포판은 자동 생성하지 않는다.
- WSL 기능을 새로 켜거나 재부팅 대기 상태이면 3010으로 멈추고 사용자가 재부팅한 뒤 설치기를 다시 실행한다. 자동 재부팅·로그인 후 자동 재개 등록은 하지 않는다. 상태 조회 실패나 다운로드 실패는 재부팅 필요로 오인하지 않는다.
- WSL 준비 작업은 시스템 범위 mutex로 중복 실행을 막는다. NSIS 본체와 AI 설정은 사용자 권한을 유지한다.
- Docker Desktop은 공식 WinGet 패키지가 제공하는 `machine` 범위로 설치한다(1.1.5, S15P31A406-470). `user` 필터는 해당 설치기를 제외해 최초 설치가 `0x8A150010`으로 실패하므로 사용하지 않는다. `--override "install --backend=wsl-2 --no-windows-containers"`로 기본 인수의 `--accept-license`를 제외하며, 필요한 UAC와 이용 조건은 사용자가 직접 확인한다. 기존 앱은 재사용하며 Docker 설정·context를 강제 변경하지 않는다.
- 설치 완료 판정은 Desktop의 WSL2 설정이 꺼져 있지 않은지 확인하고, 포함된 CLI로 고정된 로컬 `dockerDesktopLinuxEngine` named pipe에 접속해 Linux 엔진인지 확인하며, `docker-desktop` WSL 배포판이 실행 중인지 확인한다. 원격 context나 Windows/Hyper-V 엔진을 준비 완료로 처리하지 않는다.
- 필수 환경이 준비되기 전에는 도우미 파일·Windows 실행 주소·AI 연결 설정을 바꾸지 않는다. 외부 프로그램 설치는 되돌리지 않으며 WSL 배포판·Docker 데이터·프로젝트를 삭제하지 않는다.
- 1.1.2부터 설치·업데이트 선택을 기준으로 해당 설치 파일의 서버 설정을 자동 적용한다. 서버 변경 확인창을 추가하지 않으며, 선택한 AI의 GSCode 연결 백업·복구와 외부 변경 감지는 유지한다.
- 읽기 전용 설치 확인은 로컬 E2E 포털 `gscode.localhost`도 명시적으로 허용한다. 유사 호스트는 거절하며 기획 실행·진행 조회·취소는 기존의 설치 서버 검증을 유지한다.
- 1.1.3부터 웹 설치 확인에도 WSL2를 노출한다. 설치기와 같은 버전·Windows 기능 검사로 준비 여부를 판단하고, 이전 도우미 응답에 WSL 필드가 없으면 미확인으로 처리한다.

## 범위와 검증 한계

Windows PowerShell 5.1을 유지한다. Windows의 가상화 설정·관리자 권한·지원 OS·인터넷 연결과 Docker Desktop의 회사 사용 조건은 필요하다. Docker의 Windows 지원 조건을 만족하지 못하는 PC는 준비 완료로 처리하지 않는다.

PGlite JDBC 호환성 검증은 선택 도구로 보존한다. Docker 컨테이너의 구체적인 앱 런타임·DB 구성은 표준 템플릿과 별도 후속 작업을 따른다. 운영 PostgreSQL과 플랫폼 스키마는 변경하지 않는다.

자동 검증은 OS 설치·다운로드를 대체한 WSL/Docker 단위 검사와 실제 NSIS의 격리 설치·재부팅 반환·실패·복구·제거 검사로 수행한다. 미설치 Windows의 UAC·기능 활성화·재부팅·Docker 공식 설치는 별도 수동 검증이 필요하다.

공식 근거: [WSL 설치](https://learn.microsoft.com/en-us/windows/wsl/install), [WSL 명령](https://learn.microsoft.com/en-us/windows/wsl/basic-commands), [Docker Desktop Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/), [Docker WSL2 백엔드](https://docs.docker.com/desktop/features/wsl/).
