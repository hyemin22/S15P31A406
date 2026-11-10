$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new()
$module = Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force -PassThru
$fixture = Join-Path $env:TEMP ('gscode-git-identity-' + [Guid]::NewGuid().ToString('N'))
$root = Join-Path $fixture 'installed'
$cache = Join-Path $fixture 'resume/git-identity.json'
$repo = Join-Path $root 'projects/project-1/한글 앱'
$null = New-Item -ItemType Directory -Path $root, $repo -Force
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action } catch { $failed = $true }; Equal $failed $true }
& $module {
  $script:identity = [pscustomobject]@{ name = '테스트 직원'; email = 'employee@example.test' }
  function script:Get-GSCodeConfig { param($Root); [pscustomobject]@{ mcpUrl = 'https://portal.example.test/mcp'; gitlabUrl = 'https://git.example.test' } }
  function script:Invoke-WebRequest {
    param($Uri, $Method, $Body, $ContentType, [switch]$UseBasicParsing, $MaximumRedirection, $TimeoutSec)
    if ($Uri -ne 'https://portal.example.test/api/v1/plugins/gscode/installer-identity' -or $Method -ne 'Post' -or $MaximumRedirection -ne 0 -or $Body.Keys.Count -ne 1) { throw 'Unsafe identity request' }
    [pscustomobject]@{ StatusCode = 200; Content = (@{ data = $script:identity } | ConvertTo-Json -Compress) }
  }
}
$ticket = 'cGF5bG9hZA.' + ('a' * 43)
$exe = Join-Path $fixture ('GSCode-Setup-1.1.7--' + $ticket + '.exe')
Save-GSCodeInstallerGitIdentity $root $exe $root $cache
Equal ([IO.File]::ReadAllText($cache).Contains($ticket)) $false
Set-GSCodeInstalledGitIdentity $root $cache
Equal ((Get-Content (Join-Path $root 'git-identity.json') -Raw -Encoding UTF8|ConvertFrom-Json).name) '테스트 직원'
Write-Host 'PASS 로그인 이름·메일 전달, 티켓 비저장, 재개 캐시에서 설치 위치로 복원'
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
Reject { Save-GSCodeInstallerGitIdentity $root $exe $root $cache }
Equal ((Get-FileHash $cache).Hash) $before
$wrong = Get-Content $cache -Raw -Encoding UTF8|ConvertFrom-Json
$wrong.installRoot = Join-Path $fixture 'different'
Write-GSCodeJson $cache $wrong
Reject { Set-GSCodeInstalledGitIdentity $root $cache }
Write-Host 'PASS 잘못된 이름·다른 설치 위치 거절 및 기존 정보 보존'
Write-Host ('Git identity fixtures: ' + $fixture)
