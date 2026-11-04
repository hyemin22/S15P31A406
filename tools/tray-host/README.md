# GSCode Tray 본체 — 2단계

관련: S15P31A406-461·462·464, [ADR 0045](../../docs/wiki/02-architecture/adr/0045-tray-host-and-pglite-local-runtime.md).
개발 가드레일의 로컬 실행·테스트 환경을 관리하는 Windows 사용자 세션 프로그램이다.

## 빌드와 실행

Windows x64와 .NET SDK 10.0.4xx가 필요하다. SDK가 PATH에 없다면 `C:\Program Files\dotnet\dotnet.exe`로 실행하거나 터미널을 다시 연다. SDK 설치는 최종 사용자 설치 절차가 아니라 현재 개발용이다.

저장소 루트에서:

```powershell
Set-Location tools/tray-host
dotnet build GSCode.Tray.slnx
Start-Process -FilePath ./src/GSCode.Tray/bin/Debug/net10.0-windows/GSCode.Tray.exe -WindowStyle Hidden
```

메인 창 없이 Windows 알림 영역(숨겨진 아이콘 포함)에 GS 아이콘이 표시된다. 우클릭 메뉴에서 실행 작업 수·상태 폴더를 확인하고 종료한다. 실행 작업이 있으면 종료 영향을 표시한다. EXE를 다시 실행하면 기존 본체에 요청만 전달하고 새 프로세스는 종료한다. 부팅 자동 실행·기존 `gscode://` 등록 변경은 하지 않는다.

CLI로 확인·종료:

```powershell
./src/GSCode.LocalCli/bin/Debug/net10.0-windows/GSCode.LocalCli.exe status
./src/GSCode.LocalCli/bin/Debug/net10.0-windows/GSCode.LocalCli.exe stop
```

CLI에서 본체를 시작하려면 `start --host <GSCode.Tray.exe 절대 경로>`를 사용한다. `status`, `run`, `test`, `get`, `cancel`, `stop`은 이미 실행 중인 본체에 요청하며 성공 시 종료 코드 0, 오류 시 2를 반환한다. CLI는 JSON 응답을 출력한다. `stop`은 실행 작업도 종료하는 명시적 명령이다.

## 구성과 수명

| 구성 | 역할 |
| --- | --- |
| GSCode.Tray | WinForms NotifyIcon·사용자/로그인 세션별 Mutex·상주 수명·세션 종료 이벤트 |
| GSCode.Local | 현재 사용자 Named Pipe·프레임 검증·작업 기록·실행 프로파일·Windows Job Object |
| GSCode.LocalCli | 상태·실행·취소·종료를 확인하는 로컬 진단 도구 |
| GSCode.Tray.Tests / ProcessFixture | 외부 테스트 프레임워크 없이 실패 시 비정상 종료하는 Windows 검증 실행기·자식 프로세스 fixture |

- Mutex 이름은 사용자 SID·Windows 세션으로 정하고 설치 버전을 넣지 않는다. .NET의 `CurrentUserOnly`·`CurrentSessionOnly` 옵션을 사용한다. Mutex는 획득한 STA 스레드에서 해제한다.
- 기존 본체가 준비 중이거나 응답하지 않으면 최대 3회, 회당 5초만 연결한다. Mutex를 얻지 못한 전달 프로세스는 다른 본체를 만들거나 기존 본체를 종료하지 않는다.
- 상태는 `%LOCALAPPDATA%\GSCode\Tray\session-<세션 ID>`에 현재 사용자 ACL로 저장한다. `requests/<requestId>.json`은 임시 파일 flush 후 원자 교체한다. 같은 경로에는 배타적 `owner.lock`도 둔다.
- 접수 파일 저장 후 ACK한다. 같은 ID·내용은 기존 결과, 같은 ID·다른 내용은 충돌이다. 같은 프로젝트·프로파일의 실행 중 runtime 요청은 기존 작업을 재사용한다. 충돌하는 테스트·서버 실행은 `project_busy`다.
- 실행 중 작업은 최대 16개다. Named Pipe는 최대 8개 요청을 병렬 처리하고 미완성 프레임은 8초 뒤 해제한다. 프레임은 4바이트 little endian 길이 + UTF-8 JSON, 최대 64 KiB다. 중복 JSON 키·미등록 필드·모르는 동작을 거절한다.
- `accepted → running → succeeded/failed/cancelled/interrupted`를 저장한다. 재기동 시 실행 중 기록은 `interrupted`로 바꾸며 자동 재실행하지 않는다. 기록한 PID·시작 시각·실행 파일을 대조하되 기존 PID를 임의로 종료하지 않는다. 기록 손상 시 덮어쓰거나 버리지 않고 기동을 실패시킨다.
- 프로세스는 `CREATE_SUSPENDED`와 `PROC_THREAD_ATTRIBUTE_JOB_LIST`로 생성 시점부터 `KILL_ON_JOB_CLOSE` Job에 속한다. 소유 정보를 기록한 뒤 실행을 재개한다. 본체 비정상 종료와 루트 종료에서 자손을 정리한다.
- 정상 종료는 프로파일의 stdin 종료 신호 → 제한 시간 대기 → 필요 시 Job 종료 순서다. 강제 종료는 `forced_stop`으로 남긴다. 본체가 만든 Job 밖의 AI 앱·서버·DB는 건드리지 않는다.
- 데이터 폴더 잠금 핸들은 자식에게도 명시적으로 상속해 본체가 죽은 직후 DB 프로세스가 아직 종료되지 않은 틈에도 다른 소유자가 접근하지 못하게 한다. 데이터는 자동 삭제하지 않는다.

## 실행 프로파일

상태 폴더의 `profiles.json`은 로컬 사용자/후속 설치·런타임 관리 코드가 작성한다. 브라우저/IPC에서 실행 파일·명령 문자열을 받지 않는다. 프로젝트 ID와 프로파일 ID만 요청에 넣는다. 이 파일은 **현재 Windows 사용자와 동일한 신뢰 수준**의 실행 설정이다.

```json
[
  {
    "projectId": "1",
    "profileId": "dev",
    "executable": "C:\\Program Files\\nodejs\\node.exe",
    "workingDirectory": "C:\\GSCode\\projects\\1",
    "arguments": ["server.mjs"],
    "environment": { "NODE_ENV": "development" },
    "stopLine": "stop",
    "gracePeriodMs": 3000,
    "timeoutSeconds": 0,
    "dataDirectory": null
  }
]
```

위 경로는 형식 예시이며 실제 존재하는 실행 파일·작업 디렉터리로 바꾼다. `stopLine`은 프로그램이 그 stdin 프로토콜을 지원할 때만 지정한다. 예를 들어 일반 Java 앱이 `stop` 문구로 종료된다고 가정하지 않는다. 설정하지 않거나 응답하지 않으면 대기 후 Job을 종료한다. 환경 변수는 해당 자식에만 전달하며 요청 기록에 환경 값·명령 인자·stdout/stderr 원문을 저장하지 않는다.

```powershell
$requestId = [guid]::NewGuid().ToString()
./src/GSCode.LocalCli/bin/Debug/net10.0-windows/GSCode.LocalCli.exe run --project 1 --profile dev --id $requestId
./src/GSCode.LocalCli/bin/Debug/net10.0-windows/GSCode.LocalCli.exe get --target $requestId
./src/GSCode.LocalCli/bin/Debug/net10.0-windows/GSCode.LocalCli.exe cancel --target $requestId
```

## 테스트와 검토

PGlite 검증 의존성은 1단계 도구의 lockfile을 재사용한다. Node 24·Java 21이 PATH에 있어야 한다. 아래 검증은 격리된 테스트 scope와 `artifacts/`만 사용하며 사용자 본체·프로젝트는 종료하거나 초기화하지 않는다.

```powershell
npm.cmd --prefix ../pglite-probe ci --ignore-scripts --no-audit --no-fund
dotnet build GSCode.Tray.slnx
./tests/GSCode.Tray.Tests/bin/Debug/net10.0-windows/GSCode.Tray.Tests.exe
dotnet format whitespace GSCode.Tray.slnx --verify-no-changes --no-restore
```

검증 항목: 프로토콜·프레임 제한, 상태 손상·복구·PID 오인 방지, 잘못된 프로파일, 한글·따옴표·공백 인자, 동시 중복 접수, 프로젝트 경합, 취소·타임아웃·16개 제한, 20회 동시 본체 기동, 본체 강제 종료 후 자손 정리·복구, 응답 없는 소유자의 중복 기동 방지, 실제 WinForms 본체의 메인 창 없음·재기동, Node·Java 종료, PGlite 정상 close·데이터 보존·디렉터리 잠금·본체 강제 종료 후 재접속이다. 결과는 `artifacts/<실행>/results.json`에 남긴다.

2026-11-03 Windows x64에서 빌드 경고·오류 0개, 자동 검증 12/12 통과. 리뷰에서 데이터 폴더 잠금의 자식 상속, 잘못된 프로파일의 입력 검증, 원자 교체 중 일시적 공유 잠금 재시도, 실제 실행 시작 이후의 타임아웃 계산을 보완했다. 임시 읽기 잠금을 만드는 회귀 테스트도 포함한다. 자동 테스트는 실제 로그오프·절전 복귀·전원 차단을 수행하지 않는다. 세션 종료 이벤트와 Job 기반 정리는 구현했으나 해당 OS 시나리오는 실제 사용자 환경 검증 대상으로 남긴다.

3단계: 브라우저 연결·URI·Codex/Claude 어댑터. 4단계: JDK·Node·PGlite 프로파일 자동 관리, DB 업그레이드·복구, 에이전트 MCP. 5단계: 설치기·서명·CI 패키징. 현재의 PGlite 테스트는 삽입 완료 후 정상/강제 종료 사례이며 모든 손상·전원 차단의 복구를 보장하지 않는다.
