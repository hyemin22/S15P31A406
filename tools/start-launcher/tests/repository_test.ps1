$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode git test ' + [Guid]::NewGuid().ToString('N'))
$serveRoot = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'http')
$seed = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'seed')
$appsRoot = Assert-GSCodeDirectory (Join-Path $serveRoot 'apps')
$bare = Join-Path $appsRoot 'sample.git'
& git init --quiet $seed
[IO.File]::WriteAllText((Join-Path $seed 'README.md'), 'original')
& git -C $seed add README.md
& git -C $seed -c user.name=Fixture -c user.email=fixture@example.invalid -c core.hooksPath=NUL commit --quiet -m fixture
& git clone --quiet --bare -- $seed $bare
& git -C $bare update-server-info
if ($LASTEXITCODE -ne 0) { throw 'Fixture creation failed' }
$portFile = Join-Path $fixtureRoot 'port.txt'
$serverScript = Join-Path $fixtureRoot 'server.py'
$python = @'
import http.server, os, pathlib, sys
os.chdir(sys.argv[1])
class Handler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args): pass
server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
pathlib.Path(sys.argv[2]).write_text(str(server.server_port))
server.serve_forever()
'@
[IO.File]::WriteAllText($serverScript, $python)
$process = Start-Process -FilePath (Get-Command python).Source -ArgumentList @('-u', ('"' + $serverScript + '"'), ('"' + $serveRoot + '"'), ('"' + $portFile + '"')) -WindowStyle Hidden -PassThru
try {
  for ($attempt = 0; $attempt -lt 50 -and -not (Test-Path -LiteralPath $portFile); $attempt++) { Start-Sleep -Milliseconds 100 }
  $port = [IO.File]::ReadAllText($portFile)
  $origin = 'http://127.0.0.1:' + $port
  $installRoot = Assert-GSCodeDirectory (Join-Path $fixtureRoot '한글 작업 폴더')
  Write-GSCodeJson (Join-Path $installRoot 'bundle.json') @{ portalUrl = 'https://portal.example.com'; mcpUrl = 'https://api.example.com/mcp'; gitlabUrl = $origin }
  # 실제 설치처럼 Git 작성자 정보가 있는 상태에서도 기획 작업 영역의 저장소를 준비해야 한다.
  Write-GSCodeJson (Join-Path $installRoot 'git-identity.json') @{ name = 'Fixture'; email = 'fixture@example.invalid'; installRoot = $installRoot; serverUrl = 'https://api.example.com/mcp' }
  $planDir = Assert-GSCodeDirectory (Join-Path $installRoot 'workspaces/planning')
  $planPath = Join-Path $planDir 'PLAN.md'
  [IO.File]::WriteAllText($planPath, 'sample planning')
  $repoUrl = $origin + '/apps/sample.git'
  $projectName = '월별 매출 대시보드'
  $first = Initialize-GSCodeRepository $installRoot '7' $repoUrl $planPath $projectName
  if ([IO.Path]::GetFileName($first.workspace) -ne $projectName) { throw 'Planned project name was not used' }
  if (-not (Test-Path -LiteralPath (Join-Path $first.workspace '.git/config'))) { throw 'Clone did not complete' }
  if ([IO.File]::ReadAllText((Join-Path $first.workspace 'PLAN.md')) -ne 'sample planning') { throw 'Plan was not transferred' }
  [IO.File]::WriteAllText((Join-Path $first.workspace 'README.md'), 'user edit')
  $second = Initialize-GSCodeRepository $installRoot '7' $repoUrl $planPath '바뀐 이름'
  if ($second.workspace -ne $first.workspace -or [IO.File]::ReadAllText((Join-Path $first.workspace 'README.md')) -ne 'user edit') { throw 'User edits were not preserved' }
  Write-Host 'PASS 실제 Git 다운로드·한글 공백 경로·기획서 전달·재실행 수정 보존'
  $sameName = Initialize-GSCodeRepository $installRoot '9' $repoUrl '' $projectName
  if ($sameName.workspace -eq $first.workspace -or [IO.Path]::GetFileName($sameName.workspace) -ne $projectName) { throw 'Same-name projects collided' }
  $fallback = Initialize-GSCodeRepository $installRoot '10' $repoUrl ''
  if ([IO.Path]::GetFileName($fallback.workspace) -ne 'sample') { throw 'Repository name fallback failed' }
  $legacy = Join-Path $installRoot 'projects/project-11'
  & git -c core.hooksPath=NUL clone --quiet -- $repoUrl $legacy
  if ($LASTEXITCODE -ne 0) { throw 'Legacy clone failed' }
  [IO.File]::WriteAllText((Join-Path $legacy 'README.md'), 'legacy edit')
  $legacyResult = Initialize-GSCodeRepository $installRoot '11' $repoUrl '' $projectName
  if ($legacyResult.workspace -ne $legacy -or [IO.File]::ReadAllText((Join-Path $legacy 'README.md')) -ne 'legacy edit') { throw 'Legacy repository moved or changed' }
  Write-Host 'PASS 같은 이름의 앱 분리·저장소명 호환·기존 개발 폴더 보존'
  $blocked = $false
  try { Initialize-GSCodeRepository $installRoot '8' ($origin + '/apps/missing.git') '' | Out-Null } catch { $blocked = $true }
  if (-not $blocked -or (Test-Path -LiteralPath (Join-Path $installRoot 'projects/project-8'))) { throw 'Inaccessible repository was not blocked' }
  Write-Host 'PASS 접근 실패 시 저장소 다운로드 금지'
  & git -C $first.workspace remote set-url origin ($origin + '/apps/other.git')
  $blocked = $false
  try { Initialize-GSCodeRepository $installRoot '7' $repoUrl $planPath | Out-Null } catch { $blocked = $true }
  if (-not $blocked -or [IO.File]::ReadAllText((Join-Path $first.workspace 'README.md')) -ne 'user edit') { throw 'Remote mismatch was not blocked' }
  Write-Host 'PASS 다른 저장소 폴더 재사용 거절과 기존 파일 보존'
  & git -C $first.workspace remote set-url origin $repoUrl
  $runtime = Assert-GSCodeDirectory (Join-Path $installRoot 'windows')
  foreach ($name in @('GSCode.Launcher.psm1', 'GSCode.Apps.psm1', 'Save-PlanHandoff.ps1', 'Open-Project.ps1')) {
    [IO.File]::Copy((Join-Path $PSScriptRoot ('../windows/' + $name)), (Join-Path $runtime $name), $false)
  }
  # 테스트에서는 대화형 창 생성만 대체한다. 실제 인계 파일·스크립트·Git 작업은 그대로 실행한다.
  [IO.File]::AppendAllText((Join-Path $runtime 'GSCode.Launcher.psm1'), [Environment]::NewLine + 'function Start-GSCodeSession($Root, $Session, $SessionKey) { Write-GSCodeJson (Join-Path $Root ''captured-client.json'') $Session; return $true }; Export-ModuleMember -Function Start-GSCodeSession')
  & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Save-PlanHandoff.ps1') -ProjectId 12 -PlanPath $planPath -ProjectName $projectName | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'Save-PlanHandoff entrypoint failed' }
  $namedHandoff = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId 12 -CloneUrl $repoUrl | Out-String | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or [IO.Path]::GetFileName($namedHandoff.path) -ne $projectName -or [IO.File]::ReadAllText($namedHandoff.planPath) -ne 'sample planning') { throw 'Handoff lost the project name or plan' }
  & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Save-PlanHandoff.ps1') -ProjectId 7 -PlanPath $planPath | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'Legacy Save-PlanHandoff entrypoint failed' }
  $handoffResult = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId 7 -CloneUrl $repoUrl | Out-String | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or $handoffResult.path -ne $first.workspace -or $handoffResult.planPath -ne (Join-Path $first.workspace 'PLAN.md')) { throw 'Open-Project entrypoint failed' }
  if ([IO.File]::ReadAllText((Join-Path $first.workspace 'README.md')) -ne 'user edit') { throw 'Handoff changed user files' }
  Write-Host 'PASS 기획서 인계 저장과 실제 개발 전환 진입점 실행'
  $claudeRequest=Read-GSCodeRequest ('gscode://plan?requestId='+[Guid]::NewGuid().ToString('D')+'&idea='+[Uri]::EscapeDataString($projectName)+'&client=claude')
  $claudeSession=Get-GSCodeSession $installRoot $claudeRequest
  $claudePlan=Join-Path $claudeSession.workspace 'PLAN.md'
  [IO.File]::WriteAllText($claudePlan,'claude plan preserve')
  & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Save-PlanHandoff.ps1') -ProjectId 13 -PlanPath $claudePlan -ProjectName $projectName | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'Claude Save-PlanHandoff failed' }
  $claudeResult=& (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId 13 -CloneUrl $repoUrl -Client claude | Out-String | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or [IO.Path]::GetFileName($claudeResult.path) -ne $projectName -or [IO.File]::ReadAllText($claudeResult.planPath) -ne 'claude plan preserve') { throw 'Claude project name or PLAN lost' }
  $captured=Get-Content -Raw -Encoding UTF8 (Join-Path $installRoot 'captured-client.json') | ConvertFrom-Json
  if ($captured.client -ne 'claude' -or $captured.workspace -ne $claudeResult.path) { throw 'Claude request routed to wrong client or workspace' }
  if ([IO.File]::ReadAllText($claudePlan) -ne 'claude plan preserve') { throw 'Original Claude PLAN changed' }
  Write-Host 'PASS Claude 기획 폴더에서 실제 개발 전환까지 프로젝트명·PLAN·클라이언트 보존'

  $projectId = 14
  foreach ($client in @('codex', 'claude')) {
    $request = Read-GSCodeRequest ('gscode://plan?requestId=' + [Guid]::NewGuid().ToString('D') + '&idea=' + [Uri]::EscapeDataString($projectName) + '&client=' + $client)
    $planning = Get-GSCodeSession $installRoot $request
    $sourcePlan = Join-Path $planning.workspace 'PLAN.md'
    [IO.File]::WriteAllText($sourcePlan, ($client + ' same conversation plan'))
    & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Save-PlanHandoff.ps1') -ProjectId $projectId -PlanPath $sourcePlan -ProjectName $projectName | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Planning handoff failed' }
    $capture = Join-Path $installRoot 'captured-client.json'
    Remove-Item -LiteralPath $capture
    $prepared = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId $projectId -CloneUrl $repoUrl -Client $client -PrepareOnly -WorkspaceRoot $planning.workspace | Out-String | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or -not $prepared.prepared -or $prepared.opened -or (Test-Path -LiteralPath $capture)) { throw 'Prepare-only opened a new conversation' }
    if ([IO.Path]::GetDirectoryName($prepared.path) -ne $planning.workspace -or [IO.Path]::GetFileName($prepared.path) -ne ('app-' + $projectId)) { throw 'Repository was not prepared in a short child folder' }
    if ([IO.File]::ReadAllText($prepared.planPath) -ne ($client + ' same conversation plan') -or [IO.File]::ReadAllText($sourcePlan) -ne ($client + ' same conversation plan')) { throw 'Preparation lost the plan' }
    [IO.File]::WriteAllText((Join-Path $prepared.path 'README.md'), 'same conversation edit')
    $repeated = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId $projectId -CloneUrl $repoUrl -Client $client -PrepareOnly -WorkspaceRoot $planning.workspace -ProjectName '다른 이름' | Out-String | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $repeated.path -ne $prepared.path -or (Test-Path -LiteralPath $capture) -or [IO.File]::ReadAllText((Join-Path $prepared.path 'README.md')) -ne 'same conversation edit') { throw 'Repeated preparation changed the workspace or opened a session' }
    # 나중에 포털에서 다시 열어도 기획 대화에서 준비한 저장소·미커밋 수정을 그대로 재사용한다.
    $reopened = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId $projectId -CloneUrl $repoUrl -Client $client | Out-String | ConvertFrom-Json
    $captured = Get-Content -Raw -Encoding UTF8 $capture | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or -not $reopened.opened -or $reopened.path -ne $prepared.path -or $captured.client -ne $client -or $captured.workspace -ne $prepared.path) { throw 'Portal reopen lost the prepared workspace or client' }
    if ([IO.File]::ReadAllText((Join-Path $reopened.path 'README.md')) -ne 'same conversation edit') { throw 'Portal reopen lost user edits' }
    Write-Host ('PASS ' + $client + ' 현재 대화 작업 영역의 저장소 준비·PLAN 보존·새 대화 미실행·재실행·포털 재개')
    $projectId++
  }

  $blocked = $false
  try { Initialize-GSCodeRepository $installRoot '16' $repoUrl '' $projectName $fixtureRoot | Out-Null } catch { $blocked = $true }
  if (-not $blocked -or (Test-Path -LiteralPath (Join-Path $fixtureRoot 'project-16'))) { throw 'Workspace outside planning area was accepted' }
  $indexPath = Join-Path $installRoot 'projects/project-14/GSCode.workspace.json'
  Write-GSCodeJson $indexPath @{ directoryName = $projectName; repositoryPath = $seed }
  $blocked = $false
  try { Initialize-GSCodeRepository $installRoot '14' $repoUrl '' | Out-Null } catch { $blocked = $true }
  if (-not $blocked -or [IO.File]::ReadAllText((Join-Path $seed 'README.md')) -ne 'original') { throw 'Stored workspace escaped planning area' }
  Write-Host 'PASS 기획 작업 영역 밖의 준비 위치·저장된 경로 거절과 기존 파일 보존'

  $projectId = 17
  foreach ($client in @('codex', 'claude')) {
    $request = Read-GSCodeRequest ('gscode://plan?requestId=' + [Guid]::NewGuid().ToString('D') + '&idea=' + ('P' * 40) + '&client=' + $client)
    $planning = Get-GSCodeSession $installRoot $request
    $longName = 'N' * 60
    $prepared = Initialize-GSCodeRepository $installRoot $projectId $repoUrl '' $longName $planning.workspace
    if ([IO.Path]::GetDirectoryName($prepared.workspace) -ne $planning.workspace -or [IO.Path]::GetFileName($prepared.workspace) -ne ('app-' + $projectId)) { throw 'Long name was repeated in the repository path' }
    & git -C $prepared.workspace status --porcelain | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Prepared repository cannot be used by Git' }
    $remote = (& git -C $prepared.workspace remote get-url origin | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $remote -ne $repoUrl) { throw 'Prepared repository origin is inaccessible' }
    Write-Host ('PASS ' + $client + ' 긴 설명·프로젝트명의 짧은 저장 경로와 실제 Git 접근')
    $projectId++
  }

  $recoveryWorkspace = Assert-GSCodeDirectory (Join-Path $installRoot 'workspaces/recovery')
  $missingPlan = Join-Path $recoveryWorkspace 'PLAN.md'
  $blocked = $false
  try { Initialize-GSCodeRepository $installRoot '19' $repoUrl $missingPlan 'Recovery' $recoveryWorkspace | Out-Null } catch { $blocked = $true }
  if (-not $blocked) { throw 'Missing plan was not rejected' }
  $recoveryIndex = Get-Content -LiteralPath (Join-Path $installRoot 'projects/project-19/GSCode.workspace.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  if (-not $recoveryIndex.PSObject.Properties['repositoryPath'] -or -not (Test-Path -LiteralPath (Join-Path $recoveryIndex.repositoryPath '.git'))) { throw 'Handoff failure lost the cloned repository location' }
  [IO.File]::WriteAllText((Join-Path $recoveryIndex.repositoryPath 'README.md'), 'preserve after failed handoff')
  $portalRecovery = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId 19 -CloneUrl $repoUrl -ProjectName Recovery -PlanPath $planPath | Out-String | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or $portalRecovery.path -ne $recoveryIndex.repositoryPath -or [IO.File]::ReadAllText((Join-Path $portalRecovery.path 'README.md')) -ne 'preserve after failed handoff') { throw 'Portal recovery cloned again or lost user edits' }
  if (Test-Path -LiteralPath (Join-Path $installRoot 'projects/project-19/Recovery')) { throw 'Portal recovery created a duplicate repository' }
  $retry = & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -File (Join-Path $runtime 'Open-Project.ps1') -ProjectId 19 -CloneUrl $repoUrl -ProjectName Recovery -PlanPath $planPath -PrepareOnly | Out-String | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or -not $retry.prepared -or $retry.opened -or $retry.path -ne $portalRecovery.path) { throw 'Preparation retry did not reuse the recovered repository' }
  Write-Host 'PASS Clone 후 PLAN 인계 실패·포털 재개·준비 재시도에서 중복 Clone 방지와 수정 보존'

  $legacyPlanning = Join-Path $recoveryWorkspace 'project-20/LegacyPlanning'
  $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($legacyPlanning))
  & git -c core.hooksPath=NUL clone --quiet -- $repoUrl $legacyPlanning
  if ($LASTEXITCODE -ne 0) { throw 'Legacy planning clone failed' }
  [IO.File]::WriteAllText((Join-Path $legacyPlanning 'README.md'), 'legacy planning edit')
  $legacyIndex = Assert-GSCodeDirectory (Join-Path $installRoot 'projects/project-20')
  Write-GSCodeJson (Join-Path $legacyIndex 'GSCode.workspace.json') @{ directoryName = 'LegacyPlanning' }
  $legacyRecovered = Initialize-GSCodeRepository $installRoot '20' $repoUrl $planPath 'LegacyPlanning' $recoveryWorkspace
  $legacyPortal = Initialize-GSCodeRepository $installRoot '20' $repoUrl $planPath 'LegacyPlanning'
  if ($legacyRecovered.workspace -ne $legacyPlanning -or $legacyPortal.workspace -ne $legacyPlanning -or [IO.File]::ReadAllText((Join-Path $legacyPlanning 'README.md')) -ne 'legacy planning edit') { throw 'Legacy planning repository was duplicated or moved' }
  if (Test-Path -LiteralPath (Join-Path $recoveryWorkspace 'app-20')) { throw 'Legacy planning recovery created a second repository' }
  Write-Host 'PASS 이전 중첩 경로의 미기록 저장소·미커밋 수정 보존과 포털 재사용'

  Write-Host "13 repository scenarios passed; fixtures: $fixtureRoot"
} finally {
  if (-not $process.HasExited) { Stop-Process -Id $process.Id -Force }
}
