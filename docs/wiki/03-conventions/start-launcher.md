# GSCode 시작 도우미 (Windows + Codex / Claude Code)

관련: S15P31A406-214·107·109, [ADR 0027](../02-architecture/adr/0027-windows-start-launcher.md).

포털에서 Codex 또는 Claude Code를 골라 기획·개발을 시작합니다. Git·저장소 검증·PLAN 보존은 공통이고, 앱 설치·플러그인·MCP 인증·질문 UI·실행 상태는 도구별로 분리합니다. Claude 경로는 Codex를 설치하거나 Codex 인증·app-server·설정에 의존하지 않습니다. [플러그인 구조](../02-architecture/guardrail-design.md#구조)를 따릅니다.

## Claude 처음 사용하기와 Docker 준비

1. 포털의 새 앱 만들기에서 **Claude Code**를 고르고 시작 도우미 ZIP을 받습니다.
2. Claude 전용 ZIP을 새 폴더에 풀고 **Install-GSCode-Claude.cmd**를 실행합니다. Codex 전용 ZIP에는 Install-GSCode-Codex.cmd만 들어 있습니다. 공통 설치 선택 창은 없습니다.
3. 다운로드 전에 포털에서 Docker 준비 여부를 고릅니다. Docker가 필요한 앱을 로컬 실행하려면 ‘Docker도 함께 준비하기’를 체크하고 받습니다. Docker 없이 기획을 시작할 수 있습니다.
4. 없는 Git·Claude Code CLI·Claude Desktop을 WinGet의 Git.Git·Anthropic.ClaudeCode·Anthropic.Claude 사용자 범위로 설치합니다. 이미 설치되어 있으면 재사용합니다. 설치와 로그인·연결 동의는 직접 진행합니다.
5. 포털에서 Docker를 선택해 받은 파일은 Docker.DockerDesktop 설치와 엔진 상태도 확인합니다. 회사 사용 정책·이용 조건·WSL·가상화·재시작 안내를 직접 완료해야 합니다. 자동 약관 동의·WSL 활성화·재부팅·컨텍스트 변경은 하지 않습니다. 엔진이 준비되지 않으면 완료로 표시하지 않고 재실행을 안내합니다. 앱 실행 자동화 자체는 #231의 별도 범위입니다.
6. 포털의 **Claude Code에서 기획 시작**을 누릅니다. Claude 전용 MCP 연결이 인증을 요구하면 공식 로그인 화면에서 동의합니다. Code 탭에서 폴더 열기를 확인하고 준비된 문구를 전송합니다.

Claude는 전용 marketplace와 MCP 이름 **gscode-start-claude**, 관리 복사본 `claude/plugins`, `ready-claude.json`, 별도 기획 폴더와 세션 키를 사용합니다. 다른 Claude marketplace·사용자 설정은 보존합니다. 로컬 공개 CA는 NODE_EXTRA_CA_CERTS로 CLI에 전달하고 작업 폴더의 `.claude/settings.local.json` env에 기존 값을 보존해 추가합니다. Codex의 CODEX_HOME/.env나 인증은 수정하지 않습니다. CLI의 MCP 연결 확인은 회사 규칙 조회를 대신하지 않으므로 기획 스킬에서 실제 get_rules 성공을 확인합니다.

공식 근거: [Claude 설치](https://code.claude.com/docs/en/setup), [Desktop 링크와 폴더 확인](https://support.claude.com/en/articles/14729294-open-claude-desktop-with-a-link), [MCP](https://code.claude.com/docs/en/mcp), [사용자 CA](https://code.claude.com/docs/en/network-config), [Docker Windows 설치](https://docs.docker.com/desktop/setup/install/windows-install/).

## Codex 처음 사용하기

1. 포털의 새 앱 만들기에서 ‘시작 도우미 다운로드’를 누릅니다. 포털 로그인이 필요합니다.
2. 방금 받은 ZIP을 새 폴더에 풀고 그 안의 Install-GSCode-Codex.cmd를 실행합니다. 포털 다운로드 파일명 끝의 8자리 내용 식별자로 이전 묶음과 구분합니다. 예전 압축 폴더의 설치 파일을 다시 실행하면 예전 동작이 그대로 나옵니다. Codex 데스크톱 앱·Codex CLI·Git이 없으면 도우미가 다운로드·설치하고 GSCode 설치를 이어 갑니다. 앱은 열린 Microsoft Store 화면에서 설치·동의를 진행합니다. 도우미의 한국어 대기창은 설치 완료를 자동 감지하며, 스토어를 다시 열거나 설치를 중단할 수 있습니다. 터미널에 영문 Store 약관 질문을 표시하지 않습니다. Git 설치·동의 화면이 나오면 진행합니다. 기존 설치는 재사용하며 지원 명령이 없는 오래된 Codex는 업데이트를 안내합니다.
3. 설치를 마치면 포털로 돌아가 앱 설명을 적고 ‘Codex에서 기획 시작’을 누릅니다. 브라우저의 프로그램 열기를 허용합니다.
4. Codex 로그인과 GSCode 연결 동의가 나오면 본인이 직접 진행합니다. 토큰을 복사하거나 입력하지 않습니다. Codex 데스크톱 앱에는 작업 폴더와 요청 문구가 준비됩니다. 문구를 전송하면 기획이 시작됩니다.
5. 기획만 저장 옵션을 고르면 프로젝트를 만들지 않습니다. 만들기를 선택해도 기획·회사 규칙 확인과 사용자의 생성 승인을 먼저 거칩니다.

## 프로젝트 생성 후

Claude를 사용하면 아래 메뉴와 저장소 안내에서 **Claude Code에서 개발 이어가기**를 고릅니다. 도우미는 같은 앱 저장소를 열고 기획서를 전달합니다. 개발 대화는 디자인·레이아웃 시안을 먼저 보여 주고 한 번 승인받은 뒤 구현합니다. 별도 구현 계획 승인은 추가하지 않습니다.

회사 메일의 GitLab 초대를 수락한 뒤, **GSCode 포털 → 대시보드 → 해당 앱 → 내 앱 관리 → Codex에서 개발 이어가기**를 누릅니다. 저장소 안내 화면에서 같은 이름의 실행 버튼을 누르면 Codex가 MCP로 앱 정보를 조회하고 사용자 Git 자격 증명으로 접근을 확인합니다. 그 뒤 도우미가 저장소를 내려받고 해당 위치의 Codex를 엽니다. 개발 시안 승인 후 같은 범위의 구현·오류 수정·검사는 자율 진행합니다.

기획 대화는 확인된 포털 주소와 프로젝트 번호로 `/projects/<projectId>/repository`의 ‘개발 이어가기 화면 열기’ 링크를 함께 안내합니다. Codex 앱 내부나 GitLab 저장소에서 버튼을 찾을 필요는 없습니다. 포털 주소를 확인할 수 없으면 위 메뉴 경로를 안내합니다.

기획을 도우미에서 진행했다면 저장한 PLAN을 개발 폴더로 전달합니다. 기존 PLAN과 다르면 PLAN.imported-<내용 해시>.md로 보존하며 기존 파일을 덮어쓰지 않습니다. 원래 다른 위치에서 기획했다면 파일을 임의로 탐색하지 않고 직접 전달을 안내합니다.

## 설치·연결 문제

- 포털에 ‘실행을 요청했어요’가 나와도 설치나 연결이 완료됐다는 뜻은 아닙니다. 열리지 않으면 설치 파일을 다시 실행합니다.
- 다운로드 401: 포털에 다시 로그인합니다. 503 ERR-PLUGIN-02: 서버의 MCP·GitLab 주소 설정을 담당자가 확인합니다.
- 기획·개발 대화는 Codex 데스크톱 앱에서 진행합니다. 앱이 없으면 Microsoft Store 공식 패키지(9PLM9XGG6VKS, OpenAI.Codex)로 설치합니다. CLI는 플러그인 설치·설정·MCP 연결 준비에만 사용합니다. 최초 설치 시 앱이 이미 실행 중이었다면 완전히 종료했다 다시 열어 새 설정을 적용합니다.
- Git은 공식 안내의 WinGet Git.Git(사용자 범위)로 준비합니다. WinGet이 없으면 공식 앱 설치 관리자 설치 화면을 열고 완료 후 이어갑니다.
- Codex CLI는 공식 PowerShell 설치 파일의 유효한 OpenAI 게시자 서명을 확인한 뒤 검증한 0.163.0을 설치합니다. 서명 확인·다운로드·설치에 실패하거나 취소되면 완료로 표시하지 않습니다. 설치 직후와 새 Codex 창에서 PATH를 다시 읽습니다.
- Codex가 오래되어 plugin add를 지원하지 않으면 업데이트 안내를 따릅니다. 확인한 CLI는 0.163.0이며 실제 지원 명령을 검사합니다.
- GitLab 접근 실패: 초대 수락과 사용자의 Git 로그인을 확인합니다. 플랫폼 서비스 계정의 토큰을 사용하지 않습니다.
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

로컬 E2E에서는 이미 설치된 mkcert 공개 CA와 기존 CA 묶음을 합쳐 도우미·Codex 프로세스의 CODEX_CA_CERTIFICATE에 적용합니다. 실제 MCP 검사와 재로그인도 같은 환경을 상속합니다. 앱은 셸 환경을 받지 않을 수 있어 공식 Codex dotenv(`CODEX_HOME/.env`, 기본 `%USERPROFILE%/.codex/.env`)의 CODEX_CA_CERTIFICATE 한 키도 설정합니다. 기존 공개 CA·다른 설정·주석은 보존하고, 중복 설정·없는 CA·개인키는 거절합니다. 앱용 CA 설정이 처음 생기거나 바뀐 실행은 성공으로 넘기지 않고 앱 완전 종료·재시작을 안내합니다. 운영 서버에는 이 설정을 쓰지 않으며 OS 신뢰 저장소·Windows 환경 변수·TLS 검증은 변경하지 않습니다. CLI 검사 성공과 앱 안 도구 사용 가능 여부는 구분하며 실제 앱에서 재시작·MCP 재연결·전체 왕복을 추가 확인합니다.

전용 마켓은 gscode-start, 플러그인은 gscode@gscode-start, 전용 MCP 연결은 gscode-start입니다. 기존 gscode 마켓과 다른 MCP 설정을 덮어쓰지 않습니다. Codex 공식 로컬 설정 API(config/batchWrite)로 새 플러그인을 활성화하고 기존 gscode@gscode 플러그인과 새 플러그인의 중복 MCP 연결을 비활성화하여 전용 연결을 사용합니다. 이 세 가지 GSCode 설정만 원자적으로 바꾸고 다른 플러그인·MCP·사용자 설정과 주석은 유지합니다. 인증 파일을 직접 읽지 않고 codex mcp login을 사용합니다.

앱 전달은 공식 codex://new?path=<절대 폴더>&prompt=<인코딩한 문구>를 사용합니다. 명시적인 GSCode 플러그인 언급과 도우미 root를 문구에 함께 전달하므로 이미 열린 앱에서도 환경 변수 없이 기획서를 인계할 수 있습니다. 문구는 자동 전송하지 않습니다.

실행 주소는 gscode://plan?requestId=<UUID>&idea=<인코딩한 1~500자>&saveOnly=true|false 또는 gscode://project?projectId=<양수>입니다. 최대 6000자이고 알려지지 않은 필드·중복 필드·실행 명령·로컬 경로·저장소 URL은 받지 않습니다. 도우미 실행 주소에는 인증 정보가 없습니다.

## 사용자 확인 흐름 (2026-10-28)

아이디어 → 기획 초안 → 데이터·보안 주의사항 한 문장과 생성 승인 → 저장소 생성 → 개발 단계 디자인·레이아웃 시안 승인 → 구현·검사 → 확인용 배포 승인·요청 → 확인용 화면 검토 → 공개 요청 승인·제출 순서입니다.

기능·자료·이름을 차례로 선택하는 설문이나 별도 구현 계획 승인을 기본으로 요구하지 않습니다. 기획서는 추정과 확인한 사실을 구분해 먼저 작성합니다. 디자인 확인은 저장소 생성 후 개발 대화에서 진행합니다. 같은 확인용 배포 동의는 commit·push·배포 요청을 포함합니다. 새 데이터·보안 영향이나 중대한 범위 변경 외에는 재승인받지 않습니다. 공개 요청과 승인자의 실제 공개 승인은 구분합니다.

아래 버전별 질문 UI 설명은 호환용 기능 이력입니다. 현재 기본 질문 순서는 이 절과 스킬의 defaultSequence를 따릅니다. 설치된 캐시·이미 열린 대화에 새 지침이 자동 적용됐다고 보지 않습니다.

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

0.4.6은 단일·복수 선택을 질문 흐름의 `multiSelect`로 구분합니다. 복수인 기능·자료 종류 fallback·입력/업로드는 한 화면의 체크박스에서 여러 값을 고르고 한 번 완료합니다. 단일은 기존 단일 질문 도구 또는 선택 화면의 라디오로 한 값만 받습니다. Vue 3·shadcn-vue·npm Pretendard로 빌드한 정적 화면을 플러그인에 포함하며 별도 설치는 필요하지 않습니다. 이 화면은 Codex 기본 질문창의 확장이 아니라 별도 웹 화면입니다. 0.4.7은 공통 컴포넌트 스타일과 카드 전체 클릭을 포함하며, 후속 조회에 시작 결과의 `sessionRoot`를 그대로 넘겨 Windows와 Codex 샌드박스의 TEMP 차이를 처리합니다. 0.4.8은 배타 항목이 없는 질문의 `exclusive`도 항상 배열로 직렬화하며, 화면은 이전 도우미의 null·빈 객체 응답도 빈 배열로 처리합니다. 실제 Windows PowerShell HTTP 응답의 배열 타입과 배포 JS의 클릭·저장을 함께 검증합니다.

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

선택 화면 준비 시 임시 JSON을 Move/Replace하던 방식이 쓰기만 허용된 작업 폴더에서 Access denied로 실패할 수 있었다. 0.5.3은 같은 파일에 배타 잠금을 걸어 상태와 답변을 쓰고, 읽기와 겹치면 최대 2초 재시도해 부분 JSON을 읽지 않는다. 파일 이름 변경·삭제 권한을 추가하지 않는다. Codex 어댑터는 권한 오류를 도구 없음으로 보지 않고 허용된 작업 위치와 필요한 실행 승인을 확인한다. 일반적인 단일 선택은 기본 질문 도구, 복수 선택은 체크박스 화면을 유지하며 Claude의 질문 UI에는 적용하지 않는다.
