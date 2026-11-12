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
  [IO.File]::WriteAllText((Join-Path $PSScriptRoot '../unexpected-identity-request'), 'called')
  throw 'Installer must not request identity'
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
$signed = Join-Path $fixture ('GSCode-Setup-1.1.8--cGF5bG9hZA.' + ('a' * 43) + '.exe')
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
# 배치 준비는 실제 파일 체크섬·연결 계획을 유지하고 OS 조회만 대체한다.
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
$installedIdentity = Join-Path $root 'git-identity.json'
[IO.File]::WriteAllText($installedIdentity, '{"name":"previous fixture","email":"previous@example.test"}', $utf8)
$installedIdentityHash = (Get-FileHash -LiteralPath $installedIdentity).Hash
foreach ($exe in @($signed, $generic, (Join-Path $fixture 'renamed-installer.exe'))) {
  Run-Support 'Preflight' @('-SetupExe',$exe,'-InstallRoot',$root,'-Clients','codex,claude','-ResultPath',$status,'-ConnectionPath',$connection)
}
Equal ([IO.File]::ReadAllText($status).Contains('wsl=ready')) $true
Equal ([IO.File]::ReadAllText($connection).Contains('required=0')) $true
Equal (Test-Path -LiteralPath ($connection + '.json')) $true
Equal (Test-Path -LiteralPath $preflightCache) $false
Equal (Test-Path -LiteralPath (Join-Path $root 'unexpected-identity-request')) $false
Equal (Get-FileHash -LiteralPath $installedIdentity).Hash $installedIdentityHash
Write-Host 'PASS 만료 티켓 파일명·공통·이름 변경 EXE 모두 로그인 조회 없이 설치 준비 통과'
$codexFixtureHome = Join-Path $fixture 'codex-home'
$null = New-Item -ItemType Directory -Path $codexFixtureHome -Force
$codexFixtureConfig = Join-Path $codexFixtureHome 'config.toml'
foreach ($enabled in @('true','false')) {
  [IO.File]::WriteAllText($codexFixtureConfig, "[mcp_servers.gscode-start]`nurl = 'https://portal.example.test/mcp'`nenabled = $enabled`n", $utf8)
  $beforeCodex = (Get-FileHash -LiteralPath $codexFixtureConfig).Hash
  Run-Support 'Preflight' @('-SetupExe',$generic,'-InstallRoot',$root,'-Clients','codex,claude','-ResultPath',$status,'-ConnectionPath',$connection)
  Equal (Get-FileHash -LiteralPath $codexFixtureConfig).Hash $beforeCodex
}
Write-Host 'PASS 새 PowerShell의 실제 설치 준비에서 enabled=true/false 허용·기존 파일 보존'
$tampered = Join-Path $root 'windows/Open-Uri.ps1'
[IO.File]::AppendAllText($tampered, "`r`n# fixture tamper", $utf8)
Run-Support 'Preflight' @('-SetupExe',$signed,'-InstallRoot',$root,'-Clients','codex,claude','-ResultPath',$status,'-ConnectionPath',$connection) 1
Equal (Test-Path -LiteralPath $preflightCache) $false
Write-Host 'PASS 로그인 조회 제거 후에도 변조 파일은 설치 전에 차단'
Write-Host ('Setup support action scenarios passed; fixtures: ' + $fixture)
