# Claude 시작 도우미로 개발 이어가기

Claude + Windows 전용이다. 시작 요청의 「시작 도우미 정보(JSON)」에서 client=claude와 절대 경로 root를 확인하고, 해당 위치의 windows/Run-Claude.ps1·Save-PlanHandoff.ps1·Open-Project.ps1이 실제로 있을 때만 적용한다. root는 PowerShell 변수로 전달하며 명령 문자열로 실행하지 않는다. 설치·전역 설정 변경을 기획 도중 임의로 수행하지 않는다.

## 플랫폼 조회와 인증

현재 Claude에 노출된 GSCode MCP 도구로 규칙과 템플릿을 실제 조회한다. 도우미는 gscode-start-claude라는 별도 연결을 등록한다. 연결이 없으면 Claude 앱의 MCP 연결 설정에서 해당 연결의 브라우저 로그인·동의를 안내한다. 독립 CLI 설치를 요구하지 않는다. 연결 상태 검사만으로 get_rules 성공을 대신하지 않는다. Codex app-server, Call-Mcp.ps1, Codex 인증 파일은 사용하지 않는다. 실제 조회 전에는 확정·생성을 진행하지 않는다.

## 기획서 전달

create_project 성공으로 projectId를 확인한 뒤, 이번에 저장한 기획서의 절대 경로와 번호·응답의 name을 변수로 전달한다.

```powershell
& (Join-Path $launcherRoot 'windows/Save-PlanHandoff.ps1') -ProjectId $projectId -PlanPath $planPath -ProjectName $projectName
```

기획만 저장했거나 생성 결과가 불확실하면 호출하지 않는다. 실패해도 원래 기획서는 보존한다. 이 단계는 Clone·코드 작성·앱 실행을 하지 않는다.

## 개발 전환

초대 안내 전에 [읽기 전용 저장소 접근 확인](../repository-access.md)을 먼저 수행한다. 접근 확인만 요청받았거나 로그인·초대 수락·재확인만 알렸으면 결과와 안내만 전달하고 종료한다. 아래 개발 전환·기획서 전달·Clone·앱 실행은 수행하지 않는다. 접근 검사에 `Open-Project.ps1`을 사용하지 않는다.

생성 후 개발 요청을 받으면 현재 작업 폴더의 origin과 get_project의 실제 저장소 정보를 대조한다. 해당 프로젝트가 이미 열려 있으면 현재 대화·폴더에서 PLAN·AGENTS.md·CLAUDE.md와 회사 규칙을 읽고 시안 확인으로 이어간다. 같은 프로젝트를 다시 Clone하거나 새 대화를 열지 않으며 포털 버튼을 다시 누르게 하지 않는다.

개발 폴더가 아직 없으면 get_project의 실제 repoCloneUrl과 사용자 Git 접근을 확인하고, 스크립트의 파라미터에 `PrepareOnly`·`WorkspaceRoot`가 있는지 확인한 뒤 다음을 호출한다. `$planningWorkspace`는 현재 기획 작업 폴더의 절대 경로이며 `$planPath`는 이번 기획서다. ‘개발해 줘’는 필요한 다운로드·기획서 전달을 포함하므로 별도 승인을 추가하지 않는다. 초대 수락만 알린 경우에는 실제 접근 결과만 전달하고 코드 수정을 시작하지 않는다.

```powershell
& (Join-Path $launcherRoot 'windows/Open-Project.ps1') -ProjectId $projectId -CloneUrl $cloneUrl -ProjectName $projectName -PlanPath $planPath -Client claude -PrepareOnly -WorkspaceRoot $planningWorkspace
```

도우미는 저장소 주소·origin을 검사하고 기획 작업 폴더 아래에 Clone·PLAN 복사만 수행한다. `prepared=true`와 실제 `path`·`planPath`를 확인하고 **현재 기획 채팅에서** 그 저장소의 AGENTS.md·CLAUDE.md와 회사 규칙을 읽어 시안 확인으로 이어간다. 이후 명령은 반환된 `path`를 작업 폴더로 지정하고 파일은 해당 저장소의 경로로 접근한다. `opened=false`는 이 모드에서 새 대화를 열지 않았다는 뜻이며 실패나 대기 상태가 아니다. 준비 완료를 개발·배포 완료로 설명하지 않는다. 시안 승인은 한 번만 받고 별도 구현 계획 승인은 추가하지 않으며 승인 후 범위 내 구현·검사는 자율 수행한다.

구버전 도우미에 준비 모드가 없으면 기본 `Open-Project.ps1` 호출로 대체하지 않는다. 현재 기획 작업 폴더 아래의 새 하위 폴더에 검증한 저장소를 직접 Clone하고 PLAN을 보존해 전달한 뒤 같은 채팅에서 이어간다. 기존 폴더는 origin을 대조해 재사용하며 다른 저장소·파일을 덮어쓰지 않는다. 기획 폴더 자체를 `git init`하지 않으며 새 프로젝트·대화·앱 창을 열지 않는다.

포털 안내는 사용자가 나중에 다시 열 방법을 묻거나 현재 환경에서 직접 이어갈 수 없을 때만 제공한다. Assert-GSCodeBundle로 검증한 portalUrl과 실제 projectId가 있으면 `<portalUrl>/projects/<projectId>/repository?client=claude` 링크를 제공하고, 없으면 ‘GSCode 포털 → 대시보드 → 해당 앱 → 내 앱 관리 → Claude Code에서 개발 이어가기’ 경로를 안내한다. 포털 주소를 추측하지 않는다.
