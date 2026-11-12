# 0027. Windows 시작 도우미로 포털에서 선택한 AI 도구를 연다

> 2026-11-11, S15P31A406-470: 1.1.18은 [ADR 0057](0057-launcher-identity-loopback.md)에 따라 설치 확인의 별도 로컬 HTTP 경로에서 현재 포털 사용자의 Git 작성자를 연결한다. 기존 GET은 읽기 전용으로 유지하며, 사용자 연결 POST는 설치 manifest의 정확한 portal Origin과 요청별 검증값을 검사한다. EXE 파일명·설치 준비 단계에서는 사용자 정보를 전달하지 않는다.

> 2026-11-04, S15P31A406-509: 아래 초기 CLI 기반 준비·연결 확인 방식은 [ADR 0050](0050-desktop-app-prerequisites-without-cli.md)의 데스크톱 앱 기준 방식으로 변경한다. 독립 CLI 설치·탐지는 제거하고 앱용 설정 준비와 앱에서의 로그인·연결 동의를 구분한다.

> 2026-11-09, S15P31A406-536: 기획 직후 개발 인계는 `Open-Project.ps1 -PrepareOnly -WorkspaceRoot`로 Clone·PLAN 전달만 수행하고 Claude·ChatGPT의 현재 기획 채팅에서 이어간다. 기획 작업 폴더 아래의 실제 저장소 경로를 프로젝트 인덱스에 보존해 포털 재개에도 재사용한다. 별도 포털 실행으로 나중에 다시 여는 기존 앱 실행 경로는 유지한다([사용법](../../03-conventions/start-launcher.md#프로젝트-생성-후)).

> 같은 이슈의 1.1.15 수정: 기획 중 새 저장소는 `기획 폴더/app-<번호>` 한 단계로 줄이고, 이동 후 실제 Git 접근을 확인한다. 위치 기록을 Clone 전으로 옮겨 작성자 설정·PLAN 전달 실패 후에도 같은 저장소에서 재개한다. 기존 저장소는 이동하지 않는다.

- 상태: 제안 (S15P31A406-214에서 구현·검증, 팀 검토 후 승인)
- 관련: S15P31A406-107, S15P31A406-109, ADR 0018·0019·0020

## 배경

비개발자가 plugins 경로와 명령을 직접 입력하면 설치·작업 위치·MCP 연결에서 실수하기 쉽다. 포털에서 기획을 시작하고 실제 앱 저장소로 이동하는 과정을 자동화한다.

## 결정

- Windows PowerShell 5.1과 기존 Git·선택한 AI CLI를 사용한다. 별도 데스크톱 프레임워크·상주 HTTP 서버·DB 테이블을 추가하지 않는다.
- Codex 질문 도구에 복수 체크 기능이 없으면 질문 하나의 임시 선택 화면을 제공한다(0.4.6). 기존 Vue 3·shadcn-vue·npm Pretendard로 빌드한 자원을 묶고, PowerShell이 127.0.0.1 임시 포트에서만 제공한다. 무작위 세션 경로·동일 Origin 제출을 검사하고 단일/복수/배타 값을 검증한다. 완료·취소·최대 10분 만료 시 서버를 종료하며 상주 서비스·관리자 설정·새 DB는 만들지 않는다. 화면 선택은 필드 답변이며 프로젝트 생성 승인을 대신하지 않는다.
- GUIDE-05는 빌드 때 포함한 도우미·플러그인을 인증된 ZIP으로 제공한다. 서버가 설정한 MCP 주소와 GitLab 허용 주소, 파일별 SHA-256을 묶음 manifest에 넣는다. 체크섬은 손상 검사용이며 배포자 신원 검증은 HTTPS와 배포 경로에 의존한다.
- 사용자가 다운로드한 설치 파일을 처음 한 번 실행한다. 설치는 사용자 범위(%LOCALAPPDATA%/GSCode), 실행 주소 등록은 HKCU에만 한다. PowerShell 실행 정책은 실행 프로세스에만 적용하며 조직 정책은 우회하지 않는다.
- client는 codex·claude만 허용하고 생략 시 기존 Codex로 해석한다. gscode://plan은 요청 UUID·앱 설명·기획만 저장 여부, gscode://project는 프로젝트 ID와 선택한 client만 받는다. 외부 URI에서 실행 명령·파일 경로·저장소 URL·토큰을 받지 않는다. 알 수 없는 필드·중복 필드·길이 초과를 거절한다.
- 도우미는 JSON 파일로 사용자 입력을 전달하고, 공식 codex://new 링크의 path·prompt로 검증된 폴더와 시작 문구를 Codex 데스크톱 앱에 전달한다. 문구를 실제로 전송하는 것은 사용자다. 브라우저의 실행 요청만으로 연결 성공을 표시하지 않는다.
- Codex가 get_project로 조회한 저장소만 로컬 Open-Project.ps1로 넘긴다. 도우미는 GitLab origin·경로를 다시 검사하고 git ls-remote 후 Clone한다. 기존 저장소의 origin이 다르거나 심볼릭 링크·junction이면 거절한다. 기존 수정·기획서는 보존한다.
- Codex 자체 인증과 MCP OAuth, Git 자격 증명은 각각 기존 도구가 처리한다. 도우미는 토큰 저장 파일을 읽지 않는다. CLI로 등록한 전용 MCP 연결을 사용하고, 공식 로컬 config/batchWrite로 GSCode 플러그인 세 키만 원자적으로 설정해 중복 연결을 비활성화한다. 다른 설정과 주석은 보존한다. CLI는 설치·연결 준비에만 사용한다.
- 기획 실행 전 공식 app-server의 mcpServerStatus/list로 실제 필수 도구 탐색을 확인한다. 저장된 인증 상태는 연결 성공 근거가 아니다. 명확한 인증 만료만 OAuth 로그인 1회와 새 연결 재검사로 복구하고, TLS·서버 장애·도구 누락은 중단한다. 로컬 공개 CA는 검사·로그인 자식 프로세스에 전달하며 앱에는 공식 CODEX_HOME/.env의 CODEX_CA_CERTIFICATE 한 키로 전달한다. 기존 CA·다른 설정은 보존하고 앱 재시작을 안내한다. 운영 서버·OS 신뢰 저장소·Windows 환경 변수는 변경하지 않는다.
- 프로젝트 생성은 기존 기획 스킬의 규칙 확인·승인 절차를 유지한다. 기획만 저장하면 생성·Clone하지 않는다. 초대 수락과 Git 접근 확인 뒤 사용자에게 개발 이어가기를 확인하고 저장소를 연다.

## 검증과 제한

실행 주소 파싱, 인자 전달, 재실행, 저장소와 PLAN 보존, 설치 묶음·인증 API와 포털 UI를 자동 검증한다. 실제 브라우저→Windows 실행 승인→Codex 로그인→MCP OAuth→GitLab 초대→Clone은 별도 실제 사용자 시나리오로 검증한다. 자동 테스트만으로 그 흐름이 성공했다고 말하지 않는다.

Codex 앱·CLI·Git이 없는 PC는 도우미에서 준비한다. 앱은 Microsoft Store 공식 패키지(9PLM9XGG6VKS)의 제품 페이지를 연다. WinGet의 Store 설치는 터미널 약관 질문을 표시하므로 사용하지 않는다. 한국어 Windows 기본 대기창에서 설치 여부를 자동 감지하고 재열기·취소를 제공한다. 약관은 사용자가 Store 화면에서 직접 확인·동의한다. Git은 공식 안내의 WinGet Git.Git 사용자 범위 설치를 사용하고, Codex CLI는 공식 PowerShell 설치 파일의 유효한 OpenAI 게시자 서명을 검사한 뒤 검증한 0.163.0을 설치한다. 이미 설치된 도구는 재사용하고 설치 후 재탐지 실패·취소·다운로드 오류에서 중단한다. 데스크톱 앱과 CLI는 별도이며 사용자의 기획·개발 화면은 데스크톱 앱이다. macOS·Linux 자동 실행은 후속 지원이며 기존 수동 설치 안내를 유지한다. 자동 업데이트는 설치 파일 재실행으로 제공하고 작업 폴더는 건드리지 않는다.

공식 계약: [앱 딥링크](https://learn.chatgpt.com/docs/reference/commands#chats), [로컬 설정 API·MCP 상태 조회](https://learn.chatgpt.com/docs/app-server), [Windows 설치](https://learn.chatgpt.com/docs/enterprise/windows-deployment), [CA 환경 변수](https://learn.chatgpt.com/docs/config-file/environment-variables), [데스크톱 앱의 Codex dotenv](https://learn.chatgpt.com/docs/amazon-bedrock#desktop-app-and-ide-extension).

기획 재실행의 PowerShell 초기화 오류 대응: 작업 프로세스는 CreateNoWindow=true·UseShellExecute=false로 실행해 Windows Terminal의 짧은 콘솔 생성·종료 경합 경로를 제거한다. 실패 원인을 단정하지 않고 요청 상태·초기 실행 실패를 확인하며, 종료된 작업은 같은 요청으로 재실행할 수 있다. [관련 Windows Terminal 보고](https://github.com/microsoft/terminal/issues/20717).


## Claude 경로 확장 (0.5.0)

Claude Desktop Code 탭은 공식 `claude://code/new?folder=...&q=...`로 폴더와 문구를 준비한다. 폴더 열기 확인과 전송은 사용자가 한다. Claude CLI·Desktop은 공식 WinGet Anthropic.ClaudeCode·Anthropic.Claude로 설치하고, 기존 Git은 공통으로 재사용한다. 포털에서 선택해 다운로드한 경우 Docker Desktop 설치 및 엔진 확인을 제공하되 약관·WSL·재부팅은 사용자가 처리한다. 앱 실행 자동화 #231과는 구분한다.

공통 URI 파싱·Git 검증·PLAN 전달만 공유한다. Claude는 Run-Claude.ps1·GSCode.Claude.psm1과 전용 marketplace/MCP gscode-start-claude·ready-claude.json·기획 폴더·세션 키를 쓴다. 기존 Claude marketplace·설정과 Codex 설정·OAuth는 보존한다. Claude 연결은 공식 CLI의 MCP 상태와 필요 시 mcp login으로 확인한다. 필수 도구 탐색 API가 있는 Codex와 달리, Claude의 연결 상태 검사는 실제 회사 규칙 조회를 대신하지 않는다. 기획에서 get_rules 성공을 확인해야 확정·생성한다. 클라이언트별 질문·미리보기 어댑터는 독립적으로 유지한다.

공식 근거: [Claude Desktop 링크](https://support.claude.com/en/articles/14729294-open-claude-desktop-with-a-link), [Claude 설치](https://code.claude.com/docs/en/setup), [Claude 환경 설정](https://code.claude.com/docs/en/env-vars), [Docker Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/).


0.5.1부터 설치 도구 선택은 포털에서만 한다. GUIDE-05는 client와 includeDocker에 맞는 별도 ZIP과 manifest를 반환한다. 압축 안의 실행 파일은 해당 도구 하나이며 공통 Install-GSCode.cmd와 설치용 WinForms 선택 창을 제거한다. 설치 실행 뒤 선택을 반복하지 않는다. 런타임과 사용자 작업 상태 보존·도구별 인증 분리는 유지한다.

## 설치 확인 결과 자동 전달 (S15P31A406-231, 제안)

확인 버튼 → 기존 gscode 프로토콜 열기 허용 → 읽기 전용 PowerShell 조회 → 같은 모달의 상태 표시로 한다. 결과 파일이나 새 탭을 사용하지 않는다. 최초 도우미 설치는 필요하다.

URI에는 요청 UUID·선택 도구·고정 포트 48731 또는 이전 요청의 동적 포트 범위(49152~65535)를 받는다. 1.1.17부터 포털은 48731을 사용해 무작위 선택이 Windows 예약 구간에 걸리는 실패를 방지한다(S15P31A406-214, 사용자 요청). 명령·경로·반환 주소는 받지 않는다. 도우미는 IPv4 loopback에만 TCP listener를 열고 고정 요청 경로·Host를 정확히 검증한다. 1.0.1부터 읽기 전용 설치 확인은 설치 출처와 무관하게 운영 포털의 정확한 HTTPS Origin과 HTTP/HTTPS localhost·127.0.0.1·[::1]의 임의 포트를 허용한다(S15P31A406-486, 사용자 승인). 검증한 요청 Origin으로만 CORS 응답한다. 기획 실행·상태 조회·취소는 설치 manifest의 portal Origin 검증을 유지한다. GET/OPTIONS만 처리하며 요청 크기·읽기 시간·총 생존 시간을 제한한다. 정상 GET 전송 또는 90초 만료 시 종료한다. 점유된 포트를 탈취하거나 다른 프로세스를 종료하지 않는다.

브라우저는 사용자 클릭 이후에만 무작위 요청 경로를 조회한다. 쿠키와 리다이렉트를 사용하지 않으며 결과의 요청·도구·시각·스키마를 검증한다. 취소·모달 닫기·탭 변경 시 HTTP 요청과 재시도를 중단한다. 사용자명·경로·토큰은 수집하지 않고 결과를 권한 판단에 사용하지 않는다.

상주 서버·방화벽 변경·URL ACL·브라우저 확장·새 플랫폼 API/DB는 추가하지 않는다. 새 탭과 동일 브라우저 프로필에 의존하는 fragment/BroadcastChannel 방식은 폐기했다. 대신 브라우저의 로컬 네트워크 접근 정책과 CSP가 loopback 통신을 허용해야 한다. 권한 프롬프트는 사용자가 직접 처리하며 보안 정책을 우회하지 않는다. [Chrome 공식 안내](https://developer.chrome.com/docs/modern-web-guidance/guides/security/local-network-access).

기존 프로토콜 실행 정책·서명·설치 배포 방식, 이번 loopback 통신과 GitLab 계정 제공 방식은 멘토 검토가 남아 있다. 운영 승인 완료로 간주하지 않는다.

### 기획 시작 상태 전달 확장 (S15P31A406-231)

포털은 검증된 설치 확인 응답의 `supportsPlanProgress: true`를 받은 경우에만 확장 인자를 사용한다. 확인 전·기존 응답·도구 변경·모달 재진입은 기존 URI로 실행해 구버전 도우미와 호환한다. 작업 시작 예외는 상세 원인을 로컬에 보관하고 `startFailed`만 브라우저에 전달해 일반 작업 실패와 구분한다. 버전·업데이트 정책 전체는 S15P31A406-412의 후속 범위다.

기획 URI의 선택 인자 `progressPort`로 같은 검증을 적용한 일회성 loopback 서버를 먼저 연 뒤 기존 세션 실행을 시작한다. 기존 URI는 계속 지원한다. 상태 파일은 요청 UUID·클라이언트로 내부에서 결정하며 기존 중복 실행 잠금과 프로세스 확인을 유지한다. 상태 코드는 설치 확인·플러그인 준비·연결 확인·로그인 대기·앱 열기·요청 완료·실패만 허용한다. 오류 원문·경로·기획 내용은 브라우저에 전달하지 않는다. 여러 GET으로 상태를 읽으며 최종 상태 전달 또는 10분 만료 시 서버를 닫는다. 브라우저 종료는 상태 조회만 중단하며 인증·앱 프로세스를 임의로 종료하지 않는다. 멘토 검토 범위는 그대로 유지한다.
