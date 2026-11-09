$ErrorActionPreference = 'Stop'
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$fixture = Join-Path $env:TEMP ('gscode-support-actions-' + [Guid]::NewGuid().ToString('N'))
$root = Join-Path $fixture 'bundle with spaces'
$cache = Join-Path $fixture 'resume/git-identity.json'
$null = New-Item -ItemType Directory -Path $root
Copy-Item -LiteralPath (Join-Path $launcherRoot 'windows') -Destination (Join-Path $root 'windows') -Recurse
$utf8 = [Text.UTF8Encoding]::new($true)
[IO.File]::WriteAllText((Join-Path $root 'bundle.json'), (@{ portalUrl='https://portal.example.test'; mcpUrl='https://portal.example.test/mcp'; gitlabUrl='https://git.example.test' } | ConvertTo-Json), $utf8)
# 모듈 내부의 외부 조회만 대체한다. 실제 Setup-Support 진입점과 모듈 import는 유지한다.
[IO.File]::AppendAllText((Join-Path $root 'windows/GSCode.Launcher.psm1'), @'

function Invoke-WebRequest {
  param($Uri, $Method, $Body, $ContentType, [switch]$UseBasicParsing, $MaximumRedirection, $TimeoutSec)
  if ($env:GSCODE_SUPPORT_TEST_MODE -eq 'identity-failure') { throw 'Fixture request failure' }
  if ($Uri -ne 'https://portal.example.test/api/v1/plugins/gscode/installer-identity' -or $Method -ne 'Post' -or $MaximumRedirection -ne 0 -or $Body.Keys.Count -ne 1) { throw 'Unsafe fixture request' }
  [pscustomobject]@{ StatusCode=200; Content='{"data":{"name":"테스트 직원","email":"employee@example.test"}}' }
}
'@, $utf8)
[IO.File]::AppendAllText((Join-Path $root 'windows/GSCode.ContainerRuntime.psm1'), "`r`nfunction Get-GSCodeContainerRuntime { [pscustomobject]@{running=`$true} }; Export-ModuleMember -Function *-GSCode*`r`n", $utf8)
[IO.File]::AppendAllText((Join-Path $root 'windows/GSCode.Prerequisites.psm1'), "`r`nfunction Update-GSCodeToolPath { [IO.File]::WriteAllText(`$env:GSCODE_SUPPORT_TEST_MARKER,'called') }; Export-ModuleMember -Function *-GSCode*`r`n", $utf8)
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Run-Support([string]$Action, [string[]]$Arguments, [int]$ExpectedExit = 0, [string]$Mode = '') {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Join-Path $PSHOME 'powershell.exe'
  $tokens = @('-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-File',(Join-Path $root 'windows/Setup-Support.ps1'),'-Action',$Action) + $Arguments
  $start.Arguments = ($tokens | ForEach-Object { '"' + $_ + '"' }) -join ' '
  $start.UseShellExecute = $false; $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
  $start.EnvironmentVariables['GSCODE_SUPPORT_TEST_MODE'] = $Mode
  $start.EnvironmentVariables['GSCODE_SUPPORT_TEST_MARKER'] = Join-Path $fixture 'winget-path-marker'
  $start.EnvironmentVariables['CODEX_HOME'] = Join-Path $fixture 'codex-home'
  $start.EnvironmentVariables['CLAUDE_CONFIG_DIR'] = Join-Path $fixture 'claude-home'
  $start.EnvironmentVariables['CLAUDE_CODE_PLUGIN_CACHE_DIR'] = Join-Path $fixture 'claude-home/plugins'
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync(); $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(30000)) { $process.Kill(); throw ('Support fixture timed out: ' + $Action) }
    if ($process.ExitCode -ne $ExpectedExit) { throw ('Fresh PowerShell ' + $Action + ' exit=' + $process.ExitCode + '; expected=' + $ExpectedExit + '; fixture=' + $fixture) }
  } finally { $process.Dispose() }
}
$generic = Join-Path $fixture 'GSCode-Setup-1.1.8.exe'
Run-Support 'LoadGitIdentity' @('-SetupExe',$generic,'-InstallRoot',$root,'-IdentityCache',$cache)
Equal (Test-Path -LiteralPath $cache) $false
Write-Host 'PASS 새 PowerShell에서 공용 EXE의 로그인 정보 생략'
$signed = Join-Path $fixture ('GSCode-Setup-1.1.8--cGF5bG9hZA.' + ('a' * 43) + '.exe')
Run-Support 'LoadGitIdentity' @('-SetupExe',$signed,'-InstallRoot',$root,'-IdentityCache',$cache)
Equal ((Get-Content -LiteralPath $cache -Raw -Encoding UTF8 | ConvertFrom-Json).name) '테스트 직원'
Run-Support 'ConfigureGitIdentity' @('-InstallRoot',$root,'-IdentityCache',$cache)
Equal ((Get-Content -LiteralPath (Join-Path $root 'git-identity.json') -Raw -Encoding UTF8 | ConvertFrom-Json).email) 'employee@example.test'
Write-Host 'PASS 새 PowerShell에서 로그인 정보 수신·설치 경로 저장'
$before = (Get-FileHash -LiteralPath $cache).Hash
Run-Support 'LoadGitIdentity' @('-SetupExe',$signed,'-InstallRoot',$root,'-IdentityCache',$cache) 1 'identity-failure'
Equal ((Get-FileHash -LiteralPath $cache).Hash) $before
Write-Host 'PASS 로그인 정보 조회 실패 시 중단·기존 캐시 보존'
$docker = Join-Path $fixture 'docker.ini'
Run-Support 'ProbeDocker' @('-ResultPath',$docker)
Equal ([IO.File]::ReadAllText($docker).Contains('running=1')) $true
Write-Host 'PASS 새 PowerShell에서 Docker 자동 대기 조회 의존성 로드'
$winget = Join-Path $fixture 'winget.ini'
Run-Support 'ProbeWinget' @('-ResultPath',$winget)
Equal (Test-Path -LiteralPath (Join-Path $fixture 'winget-path-marker')) $true
Equal ([IO.File]::ReadAllText($winget).Contains('[winget]')) $true
Write-Host 'PASS 새 PowerShell에서 WinGet 자동 대기 조회 의존성 로드'
$resumeRoot = Join-Path $fixture 'setup resume'
$resumeResult = Join-Path $fixture 'resume.ini'
$shortcutPath = Join-Path $fixture '설치 계속.lnk'
$resumeExe = Join-Path $resumeRoot 'GSCode-Setup.exe'
[IO.File]::WriteAllText($generic, 'fixture installer, never executed')
Run-Support 'StageResume' @('-SetupExe',$generic,'-InstallRoot',$root,'-Clients','codex,claude','-ResumeRoot',$resumeRoot,'-ResultPath',$resumeResult,'-ShortcutPath',$shortcutPath)
Equal (Test-Path -LiteralPath $shortcutPath) $true
Run-Support 'ReadResume' @('-SetupExe',$resumeExe,'-ResumeRoot',$resumeRoot,'-ResultPath',$resumeResult)
Equal ([IO.File]::ReadAllText($resumeResult).Contains('clients=claude,codex')) $true
Write-Host 'PASS 새 PowerShell에서 실제 재개 파일·바로가기 준비와 AI 선택 복원'
Run-Support 'ClearResume' @('-ResumeRoot',$resumeRoot,'-ShortcutPath',$shortcutPath)
Equal (Test-Path -LiteralPath $shortcutPath) $false
Equal (Test-Path -LiteralPath (Join-Path $resumeRoot 'resume.json')) $false
Write-Host 'PASS 새 PowerShell에서 재개 상태·임시 바로가기 정리'
# 배치 준비는 실제 파일 체크섬·연결 계획·로그인 정보 코드를 유지하고 OS 조회만 대체한다.
[IO.File]::AppendAllText((Join-Path $root 'windows/GSCode.Setup.psm1'), @'

function Get-GSCodeSetupOwner { return '' }
function Get-GSCodeSetupReport {
  return [ordered]@{git='detected';codexDesktop='detected';claudeDesktop='detected';wsl='ready';wslVersion='2.6.1';docker='detected';dockerEngine='running';wingetPath=''}
}
Export-ModuleMember -Function *-GSCodeSetup*
'@, $utf8)
$bundle = Get-Content -LiteralPath (Join-Path $root 'bundle.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$files = [ordered]@{}
Get-ChildItem -LiteralPath (Join-Path $root 'windows') -Recurse -File | ForEach-Object {
  $relative = $_.FullName.Substring($root.Length + 1).Replace('\','/')
  $files[$relative] = (Get-FileHash -LiteralPath $_.FullName).Hash.ToLowerInvariant()
}
$bundle | Add-Member -NotePropertyName schemaVersion -NotePropertyValue 1
$bundle | Add-Member -NotePropertyName files -NotePropertyValue $files
[IO.File]::WriteAllText((Join-Path $root 'bundle.json'), ($bundle | ConvertTo-Json -Depth 30), $utf8)
$preflightCache = Join-Path $fixture 'preflight/identity.json'
$status = Join-Path $fixture 'preflight-status.ini'
$connection = Join-Path $fixture 'preflight-connection.ini'
Run-Support 'Preflight' @('-SetupExe',$signed,'-InstallRoot',$root,'-Clients','codex,claude','-ResultPath',$status,'-ConnectionPath',$connection,'-IdentityCache',$preflightCache)
Equal ([IO.File]::ReadAllText($status).Contains('wsl=ready')) $true
Equal ([IO.File]::ReadAllText($connection).Contains('required=0')) $true
Equal (Test-Path -LiteralPath ($connection + '.json')) $true
Equal ((Get-Content -LiteralPath $preflightCache -Raw -Encoding UTF8 | ConvertFrom-Json).email) 'employee@example.test'
Write-Host 'PASS 단일 새 PowerShell에서 프로그램·연결·파일 체크섬 검증·로그인 준비 통합'
Remove-Item -LiteralPath $preflightCache
$tampered = Join-Path $root 'windows/Open-Uri.ps1'
[IO.File]::AppendAllText($tampered, "`r`n# fixture tamper", $utf8)
Run-Support 'Preflight' @('-SetupExe',$signed,'-InstallRoot',$root,'-Clients','codex,claude','-ResultPath',$status,'-ConnectionPath',$connection,'-IdentityCache',$preflightCache) 1
Equal (Test-Path -LiteralPath $preflightCache) $false
Write-Host 'PASS 준비 단계 통합 후에도 변조 파일은 로그인 정보 기록 전에 차단'
Write-Host ('9 setup support action scenarios passed; fixtures: ' + $fixture)
