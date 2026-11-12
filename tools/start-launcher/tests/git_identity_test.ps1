$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new()
$module = Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force -PassThru
$fixture = Join-Path $env:TEMP ('gscode-git-identity-' + [Guid]::NewGuid().ToString('N'))
$root = Join-Path $fixture 'installed'
$cache = Join-Path $root 'git-identity.json'
$repo = Join-Path $root 'projects/project-1/한글 앱'
$null = New-Item -ItemType Directory -Path $root, $repo -Force
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action } catch { $failed = $true }; Equal $failed $true }
& $module {
  $script:identity = [pscustomobject]@{ name = '테스트 직원'; email = 'employee@example.test' }
  function script:Get-GSCodeConfig { param($Root); [pscustomobject]@{ mcpUrl = 'https://portal.example.test/mcp'; gitlabUrl = 'https://git.example.test' } }
  function script:Invoke-WebRequest {
    param($Uri, $Method, $Body, $ContentType, [switch]$UseBasicParsing, $MaximumRedirection, $TimeoutSec)
    if ($Uri -ne 'https://portal.example.test/api/v1/plugins/gscode/launcher-identity' -or $Method -ne 'Post' -or $MaximumRedirection -ne 0 -or $Body.Keys.Count -ne 3 -or $Body.verifier.Length -ne 43) { throw 'Unsafe identity request' }
    [pscustomobject]@{ StatusCode = 200; Content = (@{ data = $script:identity } | ConvertTo-Json -Compress) }
  }
}
$ticket = 'cGF5bG9hZA.' + ('a' * 43)
$requestId = [Guid]::NewGuid().ToString('D')
$verifier = 'v' * 43
Save-GSCodeLauncherGitIdentity $root $ticket $requestId $verifier
Equal ([IO.File]::ReadAllText($cache).Contains($ticket)) $false
Equal ([IO.File]::ReadAllText($cache).Contains($verifier)) $false
Equal ((Get-Content (Join-Path $root 'git-identity.json') -Raw -Encoding UTF8|ConvertFrom-Json).name) '테스트 직원'
Write-Host 'PASS 실행 요청·검증값으로 이름·메일 전달, 티켓·검증값 비저장'
$savedGlobal = $env:GIT_CONFIG_GLOBAL
try {
  $env:GIT_CONFIG_GLOBAL = Join-Path $fixture 'personal.gitconfig'
  & git config --global user.name 'Personal fixture'
  & git config --global user.email 'personal@example.test'
  $before = (Get-FileHash $env:GIT_CONFIG_GLOBAL).Hash
  & git init --quiet $repo
  & git -C $repo remote add origin 'https://git.example.test/apps/fixture.git'
  Set-GSCodeRepositoryGitIdentity $root $repo
  Equal ((& git -C $repo config --local --get user.name|Out-String).Trim()) '테스트 직원'
  Equal ((& git -C $repo config --local --get user.email|Out-String).Trim()) 'employee@example.test'
  Equal ((Get-FileHash $env:GIT_CONFIG_GLOBAL).Hash) $before
  Set-GSCodeRepositoryGitIdentity $root $repo
  Write-Host 'PASS 실제 Git 저장소 로컬 설정·한글 경로·반복 적용·기존 전역 설정 보존'
  & git -C $repo config --local --unset gscode.identityManaged
  & git -C $repo config --local user.name 'Explicit local fixture'
  Set-GSCodeRepositoryGitIdentity $root $repo
  Equal ((& git -C $repo config --local --get user.name|Out-String).Trim()) 'Explicit local fixture'
  & git -C $repo remote set-url origin 'https://other.example.test/fixture.git'
  Reject { Set-GSCodeRepositoryGitIdentity $root $repo }
  Write-Host 'PASS 직접 지정한 저장소 작성자 보존, 다른 GitLab 원격 거절'
  $planningRepo = Assert-GSCodeDirectory (Join-Path $root 'workspaces/planning/app-2')
  & git init --quiet $planningRepo
  & git -C $planningRepo remote add origin 'https://git.example.test/apps/planning.git'
  Reject { Set-GSCodeRepositoryGitIdentity $root $planningRepo }
  Reject { Set-GSCodeRepositoryGitIdentity $root $planningRepo '2' }
  $indexRoot = Assert-GSCodeDirectory (Join-Path $root 'projects/project-2')
  Write-GSCodeJson (Join-Path $indexRoot 'GSCode.workspace.json') @{ directoryName = 'Planning'; repositoryPath = $planningRepo }
  Set-GSCodeRepositoryGitIdentity $root $planningRepo '2'
  Equal ((& git -C $planningRepo config --local --get user.name | Out-String).Trim()) '테스트 직원'
  Equal ((& git -C $planningRepo config --local --get user.email | Out-String).Trim()) 'employee@example.test'
  Reject { Set-GSCodeRepositoryGitIdentity $root $planningRepo '3' }
  Write-GSCodeJson (Join-Path $indexRoot 'GSCode.workspace.json') @{ directoryName = 'Planning'; repositoryPath = $repo }
  Reject { Set-GSCodeRepositoryGitIdentity $root $planningRepo '2' }
  Equal ((Get-FileHash $env:GIT_CONFIG_GLOBAL).Hash) $before
  Write-Host 'PASS 인덱스에 등록한 기획 저장소의 작성자 설정, 미등록·다른 프로젝트·경로 불일치 거절'
} finally { $env:GIT_CONFIG_GLOBAL = $savedGlobal }
$before = (Get-FileHash $cache).Hash
& $module { $script:identity = [pscustomobject]@{ name = "bad`nname"; email = 'employee@example.test' } }
Reject { Save-GSCodeLauncherGitIdentity $root $ticket $requestId $verifier }
$failedIdentity = Get-Content -LiteralPath $cache -Raw -Encoding UTF8 | ConvertFrom-Json
Equal $failedIdentity.email 'employee@example.test'
Equal $failedIdentity.connected $false
Reject { Set-GSCodeRepositoryGitIdentity $root $repo }
$before = (Get-FileHash $cache).Hash
Reject { Save-GSCodeLauncherGitIdentity $root $ticket $requestId 'invalid' }
Equal ((Get-FileHash $cache).Hash) $before
Write-Host 'PASS 실패한 연결의 이전 정보는 보존하되 저장소에 적용하지 않음'
Write-Host ('Git identity fixtures: ' + $fixture)
