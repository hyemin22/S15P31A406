# 0045. Windows 로컬 실행은 단일 Tray 본체가 관리하고 앱 개발 DB는 PGlite를 사용한다

- 상태: C# Tray 제안 철회 (2026-11-04 사용자 요청, [ADR 0049](0049-wsl-docker-local-runtime.md)으로 대체). PGlite 호환성 검증 기록은 유지한다.
- 날짜: 2026-11-03
- 결정자: 사용자 방향 지정, 팀 검토 예정
- 관련: S15P31A406-460, S15P31A406-468, S15P31A406-461~473, ADR 0027·0035·0042

## 철회 기록 (2026-11-04)

C#/.NET Tray 플랫폼의 구현·운영 부담을 줄이기 위해 기존 PowerShell 도우미를 유지하고 Docker Desktop + WSL2로 로컬 실행 환경을 준비한다. 병합된 S15P31A406-461의 C# 본체를 되돌리고, 미병합 463의 브라우저 연동은 적용하지 않는다. 아래 Tray·IPC·런타임 관리 설계는 당시 제안의 기록이며 현재 구현 지침이 아니다. JDK·Node.js·PGlite를 호스트에 일괄 설치하는 후속 계획도 진행하지 않는다.

사용자가 별도로 정한 PGlite 호환성 검증 도구는 선택 실행 도구로 남긴다. NSIS에 DB 서비스나 PGlite 런타임을 추가하지 않으며 운영 PostgreSQL 16은 변경하지 않는다.

## 당시 제안의 배경

기존 PowerShell 시작 도우미는 요청마다 실행 작업과 일회성 상태 조회 서버를 만든다. 브라우저와 AI 에이전트의 요청을 함께 받고 개발 서버·DB·테스트의 수명과 중복 실행을 관리하는 본체가 필요하다. 사용자는 별도 메인 창 없이 Tray 아이콘만 표시하고, 브라우저에서 기획 시작을 눌렀을 때 기동하도록 요청했다.

로컬 개발·테스트 DB는 사용자 결정에 따라 ElectricSQL PGlite를 사용한다. 플랫폼 및 배포 앱의 운영 DB는 기존 PostgreSQL 16 계약을 따른다. PGlite 검증은 운영 PostgreSQL의 동시성·권한·확장 호환성 검증을 대신하지 않는다.

## 검토한 선택지

1. PowerShell 요청별 실행 유지: 기존 기능 재사용은 쉽지만 작업별 프로세스·상태 소유권을 계속 분산 관리해야 한다.
2. Windows 서비스: 로그인 세션의 Tray·사용자 AI 앱 실행과 별도 관리가 필요하고 설치 권한 범위가 커진다.
3. 사용자 세션의 C#/.NET Tray 본체: 단일 실행·IPC·프로세스 추적을 한곳에 모으고 Windows 기본 알림 영역을 사용한다. 새 기술 도입 및 배포 런타임 관리가 필요하다.

선택지 3을 제안한다. C#/.NET 도입은 이 ADR의 팀 검토 대상이며, 현재 1단계는 계약과 PGlite 검증 도구만 추가한다. 실제 Tray 본체·설치 등록은 후속 단계에서 구현한다.

## 결정 제안

### 실행 수명과 요청 계약

- 부팅 자동 실행은 기본으로 등록하지 않는다. `gscode://` 또는 로컬 CLI의 명시 요청이 본체를 기동한다. 기동 후 유휴 시간만으로 종료하지 않으며 브라우저 닫기는 상태 조회만 중단한다.
- Windows 사용자 SID·로그인 세션을 기준으로 Named Mutex를 사용한다. 이름에 앱 버전을 넣지 않아 구·신 본체가 동시에 상주하지 않게 한다. Mutex·Named Pipe는 해당 사용자 범위로 제한한다. 비정상 종료로 abandoned Mutex를 인수했으면 새 작업보다 복구 검사를 먼저 수행한다.
- 추가 실행은 기존 본체의 IPC 준비 완료를 기다리고 같은 requestId로 전달한다. 접수 기록이 저장된 뒤 ACK를 반환하고 전달용 프로세스는 종료한다. 기동·종료 경합은 시간 제한과 최대 3회 재연결로 처리한다. 살아 있는 본체가 응답하지 않는다고 두 번째 본체를 띄우거나 강제 종료하지 않는다.
- 본체 상태는 `starting → ready → draining → stopped`로 관리한다. 작업 상태는 `accepted → running → succeeded/failed/cancelled/interrupted`로 관리하며, 외부 앱 열기 요청의 성공은 AI 대화 완료를 뜻하지 않는다.
- requestId와 정규화한 요청 본문을 함께 기록한다. 같은 ID·같은 내용은 기존 상태를 반환하고 같은 ID·다른 내용은 충돌로 거절한다. 프로젝트·작업 종류의 잠금은 requestId 중복 검사와 별도로 적용한다.
- 상태는 사용자 전용 디렉터리에 원자적으로 저장한다. 재기동 시 PID뿐 아니라 시작 시각·실행 파일·작업 소유권을 확인한다. 외부 AI 실행 직전/직후 중단으로 결과가 불명확한 작업은 자동 재실행하지 않고 `interrupted`로 기록한다.
- Tray 종료는 실행 작업에 미치는 영향을 표시하고 사용자 선택에 따라 정리한다. 새 요청을 중단하고 앱 서버·테스트·DB를 정상 종료한 뒤 IPC·리스너·아이콘·잠금을 해제한다. 사용자 AI 앱과 본체가 소유하지 않은 프로세스는 종료하지 않는다.
- 본체가 생성한 작업은 Job Object 등으로 자식까지 추적한다. PGlite는 정상 close·저장 완료를 우선하고 강제 종료 후 데이터 상태를 검증한다. Node·Java·DB 작업 프로세스는 존재할 수 있으나 같은 작업을 중복 생성하지 않는다.

### 브라우저와 에이전트 연결

- 기존 URI의 `check`, `plan`, `project`는 호환 어댑터로 유지하고 새 프로토콜 지원 여부를 확인한 뒤 확장한다. 외부 URI의 셸 명령·파일 경로·저장소 URL·토큰은 받지 않는다.
- 브라우저는 사용자 클릭으로 URI를 열어 본체를 기동하고 검증된 loopback 연결을 사용한다. 포트 발견·연결별 인증·사용자 세션 분리는 아래 v1 계약을 따른다. CORS만으로 인증을 대신하지 않는다.
- loopback 전용 바인딩, 정확한 Host·포털 Origin, 요청 길이·스키마·메서드 검증 및 연결별 만료를 적용한다. HTTPS 포털 CSP와 Chrome·Edge의 로컬 접속 권한은 실제 환경에서 검증한다.
- 에이전트 CLI/MCP는 같은 작업 실행부를 호출한다. 환경 확인·프로젝트 시작/종료·테스트 실행·작업 상태·로그 조회를 명시적 동작으로 제공한다. 기존 플랫폼 MCP의 인증과 로컬 IPC의 사용자 인증은 구분한다.
- 실행할 도구와 인자는 템플릿 실행 프로파일에서 정하고 ProcessStartInfo의 인자 배열로 전달한다. JDK·Node 실행 경로, JAVA_HOME·PATH·DB 설정은 해당 작업 프로세스에 넣는다.

### v1 연결·요청 규약

이 절은 후속 구현의 규약이다. 이 변경에서 리스너·URI 등록·포털 UI를 구현한 것은 아니다.

1. 포털은 클릭마다 UUID `requestId`, 암호학적 난수 32바이트 `nonce`(base64url), 49152~65535 중 임시 `port`를 만든다. `gscode://connect?v=1&requestId=…&port=…&nonce=…`만 OS에 전달한다. URI에는 기획 본문·인증 토큰을 넣지 않는다. `nonce`는 접속용 일회성 값이며 작업 실행 권한 자체가 아니다.
2. 전달용 프로세스는 SID·세션별 Named Pipe로 이 연결 요청만 전달한다. Mutex 소유자가 없을 때만 Tray 본체가 되고, 기존 본체가 준비 중이면 기다린다. 전달 ACK에는 `requestId`, `hostInstanceId`, `protocolVersion`을 담는다. 호환되지 않는 본체 버전이면 업데이트 필요 오류로 종료한다.
3. 본체는 요청받은 포트에 `127.0.0.1` 임시 리스너를 최대 90초 연다. 동시 연결 대기는 최대 4개, 같은 ID·nonce·port의 재전달은 기존 리스너를 재사용한다. 포트 충돌 시 다른 프로세스를 종료하지 않는다. 포털은 같은 작업 requestId를 유지하고 새 port·nonce로 최대 3회 연결 시도한다. 새 연결 시도는 이전 nonce를 폐기한다.
4. 포털은 해당 임시 포트의 `POST /v1/connect`에 JSON `{requestId, nonce}`를 전송한다. 서버는 설치 설정의 정확한 포털 Origin, `Host: 127.0.0.1:<port>`, JSON Content-Type, 사용자 정의 `X-GSCode-Protocol: 1`을 모두 검사한다. Origin 누락·`null`·와일드카드·임의 반사는 허용하지 않는다. OPTIONS는 허용된 헤더·메서드만 응답하며 작업을 실행하지 않는다.
5. 일회성 nonce 검증 후 본체의 OS 할당 loopback 포트, `hostInstanceId`, `protocolVersion`, 난수 32바이트 `connectionToken`, 만료 시각을 반환한다. 응답은 `Cache-Control: no-store`로 보내고 임시 리스너를 닫는다. 응답 유실 시 새 nonce로 다시 연결하며 작업은 아직 실행하지 않았으므로 중복 실행되지 않는다.
6. 이후 `/v1/requests`와 상태 조회는 `Authorization: Bearer <connectionToken>` 및 동일 Origin·Host·프로토콜 헤더를 모두 요구한다. 토큰은 Origin·본체 인스턴스에 묶고 마지막 사용 15분 뒤 만료한다. 브라우저 메모리에만 보관하고 URL·로그·localStorage에 넣지 않는다. 본체 재기동 시 모두 폐기하며 포털은 연결부터 다시 한다. 만료는 이미 접수한 작업을 취소하지 않는다.

공격 경계는 악성 웹 Origin과 다른 Windows 사용자다. 동일 Windows 사용자의 로컬 프로세스 전체를 적대적인 대상으로 격리하는 설계는 아니다. Named Pipe 접근과 상태 디렉터리는 현재 사용자로 제한한다. PGlite 소켓도 같은 사용자 계정에서 실행하는 개발 도구용이며 네트워크 서비스나 권한 경계로 사용하지 않는다. 로컬 접속 권한·CSP·브라우저 정책 때문에 연결이 막히면 원인을 표시하고 임의로 검사를 끄지 않는다.

| 항목 | 규약 |
| --- | --- |
| 공통 본문 | `protocolVersion: 1`, UUID `requestId`, 허용 목록 `action`, 해당 action의 `payload`; 모르는 필드·action 거절, UTF-8 최대 64 KiB |
| 작업 | `planning.start`, `project.open`, `runtime.start`, `runtime.stop`, `test.run`; 기획 client는 `codex` 또는 `claude`, idea는 기존 500자 한도 |
| 경로·명령 | projectId로 로컬 등록부의 작업 디렉터리를 찾고 실행 프로파일 ID로 명령을 정함. 브라우저가 지정하는 실행 파일·셸 문자열·절대 경로는 거절 |
| 접수 | `POST /v1/requests` → 상태 파일 영속 기록 후 202와 requestId·현재 상태; 같은 ID·본문은 기존 결과, 다른 본문은 409 |
| 조회·취소 | `GET /v1/requests/{requestId}`, `POST /v1/requests/{requestId}/cancel`; 조회는 이 연결에서 접수·재접수한 작업만 허용. 취소도 상태 전이로 기록 |
| 에이전트 | 현재 사용자 Named Pipe에 길이 접두사(4바이트 little endian)+같은 JSON. CLI/MCP 어댑터는 브라우저 인증 토큰 없이 OS 사용자 인증을 사용 |
| 상태 보존 | 작업 requestId·정규화 본문 해시·상태·실행 소유권은 설치 버전과 독립적인 사용자 상태 폴더에 원자 교체로 저장하고 스키마 버전을 기록. 재전송 방지 기록은 자동 삭제하지 않음. 기획 본문·로그는 토큰과 분리하고 민감값 마스킹 |
| 경합 | 동일 프로젝트의 시작·종료·테스트는 직렬화. 같은 작업이 실행 중이면 기존 상태 반환, 상충 작업은 409. `draining`에서는 새 작업 503 |
| 오류 | `invalid_request`, `conflict`, `host_busy`, `unsupported_version`, `tool_missing`, `permission_denied`, `interrupted`; 외부 응답에는 원문 예외·환경 변수·비밀값을 넣지 않음 |

`accepted` 기록 뒤 실행 전 중단된 작업과 `running` 중단 작업은 재기동 시 소유권을 조사한다. 외부 실행 여부가 불명확하면 `interrupted`로 표시하고 새 요청으로 재시도를 받는다. 외부 프로세스와 상태 파일 사이에 트랜잭션이 없으므로 exactly-once 실행을 약속하지 않는다. 중복 방지의 목적은 같은 클릭·재전송으로 실행을 반복하지 않는 것이다.

기존 `check`·`plan`·`project` 파서는 마이그레이션 기간에만 기존 검증·동작을 보존한다. 기존 URI 요청에 새 토큰을 자동 발급하거나 임의 파일 실행 기능을 추가하지 않는다. 새 포털은 v1 연결 후 본문을 POST하며, 옛 도우미와의 버전 협상·기존 경로 회귀 검증은 #463·#471에서 수행한다.

### PGlite 데이터와 연결

- Node.js 24에서 `@electric-sql/pglite`를 실행하고 Spring Boot JDBC 연결 후보로 공식 `@electric-sql/pglite-socket`을 검증한다. 패키지·WASM 버전을 고정한다.
- 프로젝트·용도(dev/test)별 PGlite 인스턴스와 파일 데이터 디렉터리를 분리한다. 개발 DB는 파일 영속 저장을 기본으로 하며 브라우저 IndexedDB·메모리 저장으로 대체하지 않는다. 데이터 디렉터리별 OS 잠금으로 다른 로그인 세션을 포함한 복수 소유를 막는다. 테스트마다 별도 디렉터리를 발급하고 개발 DB를 테스트용으로 초기화하지 않는다.
- 소켓은 `127.0.0.1`에만 연다. 로컬 연결의 JDBC·TLS·풀 설정은 운영 설정과 분리한다. 소켓 어댑터의 인증 지원과 단일 연결 기반 다중화의 한계를 확인하기 전에는 일반 PostgreSQL과 같은 권한·격리 보장을 하지 않는다.
- 현재 fullstack 템플릿은 AWS JDBC Wrapper와 HikariCP maximum-pool-size=1을 사용한다. 단순 JDBC뿐 아니라 이 조합, Flyway 마이그레이션, Hibernate 메타데이터·트랜잭션을 검증한다.
- 검증한 로컬 프로파일은 소켓 1·앱 풀 1, Flyway의 `postgresql.transactional-lock=false`, JDBC `prepareThreshold=0`, 새 풀 연결의 `DISCARD ALL`을 사용한다. 기본 Flyway 다중 연결의 대기와 재접속 prepared statement 충돌을 확인했기 때문이다. 앱·마이그레이션·에이전트 SQL 접근은 본체가 직렬화한다. 이 설정은 운영 PostgreSQL에 적용하지 않는다.
- 사용자 앱의 SQL 소유권은 ADR 0035의 Flyway 경로를 따른다. 플랫폼 공용 스키마 원본·DDL 절차(ADR 0026)는 바꾸지 않는다.
- 종료는 사용 중 쿼리 정리 → 소켓 종료 → PGlite close·저장 완료 → 프로세스 종료 순서다. 업데이트·제거는 데이터 디렉터리를 삭제하지 않는다. 초기화·삭제·기존 DB 변환은 별도 명시적 작업이다.
- PGlite 업그레이드 전 패키지 버전과 데이터 형식 호환성, 백업·복구를 확인한다. 기존 PostgreSQL 데이터 디렉터리를 그대로 연결하지 않는다.

### 설치와 환경 선택

- Tray는 .NET 10 Windows의 WinForms `NotifyIcon` 기반으로 제안한다. 현재 검증 PC는 Windows x64이며 최초 배포 대상은 `win-x64`다. x86·ARM64 지원 여부는 설치기의 아키텍처 검사와 별도로 결정한다.
- 최종 사용자가 SDK를 설치하지 않도록 self-contained 게시를 기본 후보로 둔다. .NET SDK는 개발·CI 빌드용이며 NSIS 설치 결과의 크기·서명·업데이트를 5단계에서 검증한다.
- NSIS는 선택한 AI 개발 도구, Git, JDK 21, Node 24와 고정된 PGlite 패키지를 준비한다. 기존 정상 설치를 탐지하고 재사용하며 PostgreSQL 서버 설치는 요구하지 않는다. Docker는 기존 선택 항목으로 남는다.
- 설치 시 사용자 환경 변수는 필요한 항목만 병합하고 기존 PATH를 통째로 덮어쓰지 않는다. 각 작업에는 등록된 런타임 경로와 JAVA_HOME·PATH·DB 정보를 명시적으로 전달해 다른 프로젝트나 이미 열린 셸의 환경에 의존하지 않는다.

## 단계와 검증

1. #460 설계와 #468의 JDBC 사전 검증: 이 변경. 재현 도구와 결과는 `tools/pglite-probe/`에 기록한다.
2. #461·462·464: 단일 Tray 본체·요청 상태·프로세스 관리.
3. #463·465·466: 브라우저와 Codex·Claude 기획 흐름 이관.
4. #467·468·469: 런타임·PGlite·에이전트 개발 및 테스트 연결.
5. #470·471·472·473: NSIS 설치·전환·CI·E2E.

재현 명령·검증 결과·채택 조건은 [PGlite 검증 도구](../../../../tools/pglite-probe/README.md)에 기록한다. 팀 채택 전까지 ADR 0027·0042 및 기존 설치기의 실제 동작은 전환 완료로 표시하지 않는다.

### 후속 구현의 통과 조건

| 단계 | 확인할 시나리오 |
| --- | --- |
| 2: 본체 | 동시에 20번 실행해 Tray 본체 1개, 같은 요청 1회 접수; 전달 프로세스 종료; 준비 중·종료 중 재전달; 응답 없는 기존 본체에서 복제 실행 금지 |
| 2: 복구 | ACK 전/후·외부 실행 전/후 본체 중단, PID 재사용, 상태 파일 손상, 재기동 시 interrupted 판정, 소유하지 않은 AI·Node·Java 프로세스 보존 |
| 2: 종료 | 브라우저 닫아도 작업 유지, Tray 종료 시 자식 정리와 DB 정상 close, 제한 시간 이후 강제 종료한 작업·데이터의 상태 보고 |
| 3: 브라우저 | Chrome·Edge 실제 HTTPS 포털에서 최초 접속·재접속·로컬 접속 거절·포트 충돌·멀티탭; 악성 Origin·만료 토큰·변조 requestId·기존 URI 회귀 |
| 4: DB | 앱 실행과 마이그레이션 직렬화, 프로젝트/dev/test 분리, 재시작·비정상 종료·업그레이드 백업/복구, 세션 설정 초기화, 장시간 쿼리의 종료 정책 |
| 5: 설치 | 기존 PowerShell 설치 업그레이드·실패 롤백·제거 후 데이터 보존, 구버전 본체 종료 확인 후 파일 교체 |

## 공식 근거

- [PGlite 파일 저장](https://pglite.dev/docs/)
- [PGlite Socket](https://pglite.dev/docs/pglite-socket): PostgreSQL 프로토콜 연결과 단일 연결 기반 다중화 제약.
- [Windows NotifyIcon](https://learn.microsoft.com/en-us/dotnet/api/system.windows.forms.notifyicon)
- [Named Mutex](https://learn.microsoft.com/en-us/dotnet/api/system.threading.mutex), [현재 사용자 Named Pipe](https://learn.microsoft.com/en-us/dotnet/api/system.io.pipes.pipeoptions)
- [Windows Job Objects](https://learn.microsoft.com/en-us/windows/win32/procthread/job-objects)
