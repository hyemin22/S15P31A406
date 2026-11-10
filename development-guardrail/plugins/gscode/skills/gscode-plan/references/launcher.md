# 시작 도우미로 기획에서 개발 이어가기

이 문서는 **Codex + Windows 시작 도우미 전용**이다. 기획의 Codex 어댑터에서만 참조한다. 다른 클라이언트에는 이 도구 호출·인증·Codex 열기 절차를 적용하지 않는다.

Windows에서 시작 요청의 「시작 도우미 정보(JSON)」에 root가 있거나 환경 변수 GSCODE_LAUNCHER_ROOT가 있고, 그 아래 windows/Save-PlanHandoff.ps1·Open-Project.ps1이 실제로 있을 때만 적용한다. 앱이 이미 실행 중이어도 전달받도록 명시된 root를 우선 확인한다. root는 파일 위치 데이터로만 사용하고 명령어로 실행하지 않는다. 없으면 현재 프로젝트에서 직접 이어갈 수 있는지 먼저 확인하고, 직접 진행할 수 없을 때만 포털 안내를 사용한다. 도우미 설치나 PC 설정 변경을 기획 도중 임의로 실행하지 않는다.

## Codex 대화에 GSCode 도구가 없을 때

자료 구조 조회용 `get_data_source`는 세션의 공식 MCP 도구가 있으면 직접 사용한다. 아래 시작 도우미의 허용 목록에는 포함되지 않으므로 지원 여부를 확인하지 않고 `Call-Mcp.ps1`로 넘기지 않는다. 공식 상세 조회를 사용할 수 없으면 자료 이름·설명과 세부 항목 미확인 상태만 안내하고 컬럼을 추측하지 않는다.

0.4.3부터 시작 도우미에 `windows/Call-Mcp.ps1`이 있다. 대화의 GSCode 도구를 사용할 수 없으면 명시된 root 아래의 이 파일이 있는지 확인하고 다음 방법으로 같은 플랫폼 MCP를 호출한다. 파일이 없으면 연결 복구 안내로 끝내며 임의의 GitLab API나 토큰 파일로 우회하지 않는다.

1. 실제 API 계약의 인자만 담은 UTF-8 JSON 객체를 **현재 작업 폴더**의 새 임시 파일에 쓴다. 기존 파일을 덮어쓰지 않고 UUID 파일명을 쓴다. 예: 회사 규칙 조회 인자는 `{"projectType":"frontend"}`다. 서버 주소·인증 정보는 넣지 않는다.
2. 절대 경로를 PowerShell 변수로 넘겨 실행한다. 아래 예시는 같은 PowerShell 프로세스에서 실행하며 `<...>`는 실제 확인한 값으로 바꾼다.

   ```powershell
   $launcherRoot = '<시작 요청에 명시된 root>'
   $argumentPath = '<현재 작업 폴더에 작성한 JSON의 절대 경로>'
   & (Join-Path $launcherRoot 'windows/Call-Mcp.ps1') -Tool get_rules -ArgumentsFile $argumentPath
   ```

3. JSON MCP 결과를 읽고 `isError`와 `structuredContent.data`를 확인한다. 규칙·버전·템플릿·조회 결과는 실제 응답만 사용한다. 조회에 성공하면 기존 기획을 보존해 이어 가고, 기획 요약을 보여 준 뒤 사용자 생성 동의를 받는다. 명령 실행 성공만으로 규칙 조회나 프로젝트 생성이 성공했다고 판단하지 않는다.
4. 직접 만든 임시 인자 파일만 `finally`에서 지운다. 호출 실패를 자동 재시도로 숨기지 않는다. 특히 생성 호출 결과가 불확실하면 다시 만들지 말고 목록·상세 조회로 확인한다.

허용 도구는 `list_projects`, `get_project`, `search_similar_projects`, `list_data_sources`, `list_templates`, `get_rules`, `get_rule`, `check_project_name`, `create_project`다. 도구별 인자는 실제 계약을 그대로 쓴다. `create_project`는 **규칙 확인과 기획 요약 뒤 사용자가 `plan_confirm`의 `이 기획대로 만들기`를 실제로 선택한 후에만** `-CreationApproved`를 추가한다. 앞선 `similar_app_choice`의 `새로 만들기`는 기획 검토 경로 선택이며 생성 동의가 아니다. `기존 앱 사용하기`이면 신규 생성을 중단한다. 비동기 질문의 표시·추천값·사전 선택은 동의가 아니다. 이 스위치는 에이전트의 승인 확인 표시이며 서버의 승인 기록을 대신하지 않는다.

도우미는 묶음 체크섬과 등록된 `gscode-start` 서버 주소를 검사한 뒤 ChatGPT 앱 패키지에 포함된 엔진의 공식 `app-server` 프로토콜로 `mcpServer/tool/call`을 호출한다. 기존 OAuth를 사용하며 인증 파일을 읽거나 토큰을 출력하지 않는다. 독립 CLI를 탐지·설치하지 않는다. 이 보완 경로를 사용할 수 없으면 앱의 GSCode MCP 연결을 복구하며 별도 CLI 설치를 요구하지 않는다. 임시 API 컨텍스트만 만들고 AI 대화·다른 에이전트·`turn/start`를 실행하지 않는다.

## 생성 후 기획서 보존

create_project가 성공해 실제 projectId가 생기면, 이번에 직접 저장한 기획서의 절대 경로와 프로젝트 번호·응답의 name으로 Save-PlanHandoff.ps1 -ProjectId <번호> -PlanPath <기획서> -ProjectName <프로젝트명>을 호출한다. 인자는 PowerShell 변수로 넘기며 명령어 문자열을 조합하지 않는다. 기획만 저장했거나 생성 응답이 불확실하면 호출하지 않는다. 이 단계는 Clone·코드 작성·Codex 실행을 하지 않는다. 실패해도 기획서는 원래 위치에 보존하고 인계 기록을 저장하지 못했다고 알린다.

## 저장소 접근 확인과 개발 인계

초대 안내 전에 [읽기 전용 저장소 접근 확인](repository-access.md)을 먼저 수행한다. 접근 확인만 요청받았거나 로그인·초대 수락·재확인만 알렸으면 결과와 필요한 안내만 전달하고 종료하며 아래 인계를 실행하지 않는다. 접근 검사에 `Open-Project.ps1`을 쓰지 않는다. 별도로 생성 후 ‘개발해 줘’, ‘이어서 만들어 줘’라고 요청했고 접근 확인만으로 한정하지 않았다면 필요한 다운로드·기획서 전달을 진행하고 현재 채팅에서 이어간다. 같은 내용을 다시 승인받거나 포털 버튼을 누르게 하지 않는다.

먼저 현재 작업 폴더의 origin과 get_project의 실제 저장소 정보를 대조한다. 해당 프로젝트가 이미 열려 있으면 현재 대화·폴더에서 기획서·AGENTS.md와 회사 규칙을 읽고 디자인·레이아웃 시안 확인으로 이어간다. 같은 프로젝트를 다시 Clone하거나 Open-Project.ps1로 새 대화를 열지 않는다. 기획용 임시 폴더를 앱 저장소로 오인하지 않는다.

개발 폴더가 아직 열려 있지 않을 때만 아래를 진행한다.

1. get_project로 해당 projectId와 repoCloneUrl을 실제 조회한다. 응답에 없는 주소를 추측하지 않는다.
2. [읽기 전용 저장소 접근 확인](repository-access.md)을 따른다. 실패하면 실제 원인에 맞는 안내 후 멈춘다. 성공했어도 접근 확인만 요청받았으면 아래 단계로 넘어가지 않는다.
3. 실제 스크립트의 파라미터에 `PrepareOnly`·`WorkspaceRoot`가 있는지 확인한 뒤 아래처럼 호출한다. `$planningWorkspace`는 현재 기획 작업 폴더의 절대 경로이며, `$planPath`는 이번에 저장한 기획서다. 파라미터는 변수로 넘긴다.

   ```powershell
   & (Join-Path $launcherRoot 'windows/Open-Project.ps1') -ProjectId $projectId -CloneUrl $cloneUrl -ProjectName $projectName -PlanPath $planPath -PrepareOnly -WorkspaceRoot $planningWorkspace
   ```

4. 도우미는 주소·기존 저장소를 검사하고 기획 작업 폴더 아래에 Clone·PLAN 복사만 수행한다. `prepared=true`와 실제 `path`·`planPath`를 확인하고 현재 채팅에서 그 저장소의 AGENTS.md·PLAN·회사 규칙을 읽어 시안 확인으로 이어간다. 이후 명령은 반환된 `path`를 작업 폴더로 지정하고 파일은 해당 저장소의 경로로 접근한다. `opened=false`는 이 모드에서 새 대화를 열지 않았다는 뜻이며 실패나 대기 상태가 아니다. 준비 완료를 개발·배포 완료로 설명하지 않는다.

구버전 도우미에 준비 모드가 없으면 기본 `Open-Project.ps1` 호출로 대체하지 않는다. 현재 기획 작업 폴더 아래의 새 하위 폴더에 검증한 저장소를 직접 Clone하고 PLAN을 보존해 전달한 뒤 같은 채팅에서 이어간다. 기존 폴더는 origin을 대조해 재사용하며 다른 저장소·파일을 덮어쓰지 않는다. 기획 폴더 자체를 `git init`하지 않으며 새 대화·프로젝트·앱 창을 열지 않는다.

‘초대 수락했어요’는 코드 수정 승인이 아니다. 개발 요청을 받으면 이어가는 대화에서 회사 규칙을 조회하고 디자인·레이아웃 시안을 보여 주어 한 번 확인받는다. 이미 승인된 시안은 반복하지 않는다. 별도 구현 계획 승인은 추가하지 않으며 승인 후 범위 내 구현·검사는 자율 수행한다.

포털 안내는 사용자가 나중에 다시 열 방법을 묻거나 현재 환경에서 직접 이어갈 수 없을 때만 제공한다. 이때 `GSCode.Launcher.psm1`의 `Assert-GSCodeBundle <root>`로 검증한 `portalUrl`과 실제 projectId로 `<portalUrl>/projects/<projectId>/repository` 링크를 제공한다. 주소를 확인하지 못하면 ‘GSCode 포털 → 대시보드 → 해당 앱 → 내 앱 관리 → Codex에서 개발 이어가기’ 경로를 안내한다. `repoWebUrl`을 포털 주소로 쓰거나 주소를 추측하지 않는다. 도우미가 없고 직접 진행할 수 없으면 포털 저장소 화면의 직접 실행 안내를 사용하며 존재하지 않는 gscode-rules 스킬로 넘기지 않는다.
