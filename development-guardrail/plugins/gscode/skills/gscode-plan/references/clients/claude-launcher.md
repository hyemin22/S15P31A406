# Claude 시작 도우미로 개발 이어가기

Claude + Windows 전용이다. 시작 요청의 「시작 도우미 정보(JSON)」에서 client=claude와 절대 경로 root를 확인하고, 해당 위치의 windows/Run-Claude.ps1·Save-PlanHandoff.ps1·Open-Project.ps1이 실제로 있을 때만 적용한다. root는 PowerShell 변수로 전달하며 명령 문자열로 실행하지 않는다. 설치·전역 설정 변경을 기획 도중 임의로 수행하지 않는다.

## 플랫폼 조회와 인증

현재 Claude에 노출된 GSCode MCP 도구로 규칙과 템플릿을 실제 조회한다. 도우미는 gscode-start-claude라는 별도 연결을 등록한다. 연결이 없으면 /mcp에서 해당 연결의 브라우저 로그인·동의를 안내한다. 연결 상태 검사만으로 get_rules 성공을 대신하지 않는다. Codex app-server, Call-Mcp.ps1, Codex 인증 파일은 사용하지 않는다. 실제 조회 전에는 확정·생성을 진행하지 않는다.

## 기획서 전달

create_project 성공으로 projectId를 확인한 뒤, 이번에 저장한 기획서의 절대 경로와 번호를 변수로 전달한다.

```powershell
& (Join-Path $launcherRoot 'windows/Save-PlanHandoff.ps1') -ProjectId $projectId -PlanPath $planPath
```

기획만 저장했거나 생성 결과가 불확실하면 호출하지 않는다. 실패해도 원래 기획서는 보존한다. 이 단계는 Clone·코드 작성·앱 실행을 하지 않는다.

## 개발 전환

사용자 Git 접근 확인 후 포털의 ‘대시보드 → 해당 앱 → 내 앱 관리 → Claude Code에서 개발 이어가기’를 안내한다. Assert-GSCodeBundle로 검증한 portalUrl과 실제 projectId가 있으면 `<portalUrl>/projects/<projectId>/repository?client=claude` 링크도 제공한다. 포털 주소를 추측하지 않는다.

사용자가 이미 저장소 다운로드·Claude 열기를 요청했다면 get_project의 실제 repoCloneUrl과 사용자 Git 접근을 확인한 뒤 다음을 호출한다. 같은 기획 대화라면 이번 기획서의 -PlanPath도 전달한다.

```powershell
& (Join-Path $launcherRoot 'windows/Open-Project.ps1') -ProjectId $projectId -CloneUrl $cloneUrl -Client claude
```

도우미는 저장소 주소·origin을 검사하고 기존 코드·기획서를 보존한다. Claude Desktop의 Code 탭에 폴더와 시작 문구를 준비하며, 폴더 열기 확인과 문구 전송은 사용자가 한다. opened=true는 실행 요청이지 개발·로그인 완료가 아니다. 새 대화에서도 AGENTS.md·CLAUDE.md와 회사 규칙을 확인하고 디자인·레이아웃 시안을 보여 주어 한 번 승인받는다. 별도 구현 계획 승인은 추가하지 않으며 승인 후 범위 내 구현·검사는 자율 수행한다.
