param([Parameter(Mandatory)][string]$MakensisPath, [switch]$RealClients, [switch]$RecoveryOnly, [switch]$DesktopAppsOnly, [switch]$ConnectionOnly, [switch]$ResumeOnly, [switch]$FirstInstallOnly, [switch]$AutoPrerequisitesOnly, [string]$BuildStatePath, [switch]$ComponentsOnly, [switch]$CombinedRestartOnly)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'Windows is required for native NSIS tests' }
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (-not $BuildStatePath) { $BuildStatePath = Join-Path $launcherRoot 'build/latest-build.json' }
$build = Get-Content -LiteralPath $BuildStatePath -Raw -Encoding UTF8 | ConvertFrom-Json
$id = [Guid]::NewGuid().ToString('N')
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-nsis-test-' + $id)
$payload = Join-Path $fixture 'payload'
$generated = Join-Path $fixture 'generated'
$target = Join-Path $fixture 'installed'
$null = New-Item -ItemType Directory -Path $fixture, $generated, $target
Copy-Item -LiteralPath $build.payload -Destination $payload -Recurse
$utf8 = [Text.UTF8Encoding]::new($false)
$stub = @'
param($Action, $InstallRoot, $ResultPath, $ConnectionPath, $Client, $Clients, $Transaction, $SetupExe, $ResumeRoot, $IdentityCache, $ShortcutPath, [switch]$AllowConnectionChange)
$ErrorActionPreference = 'Stop'
$requestedAction = $Action
trap {
  if ($env:GSCODE_NSIS_TEST_ERROR) { [IO.File]::AppendAllText($env:GSCODE_NSIS_TEST_ERROR, ($Action + ': ' + $_.Exception.GetType().Name + ': ' + $_.Exception.Message + [Environment]::NewLine)) }
  exit 1
}
$probePath = $ResultPath
$actions = if ($requestedAction -eq 'Preflight') { @('Probe','ConnectionPlan','ValidateTarget') } else { @($Action) }
if ($requestedAction -eq 'Preflight' -and $env:GSCODE_NSIS_TEST_LOG) { [IO.File]::AppendAllText($env:GSCODE_NSIS_TEST_LOG, ('Preflight' + [Environment]::NewLine)) }
foreach ($Action in $actions) {
  if ($requestedAction -eq 'Preflight') {
    if ($Action -eq 'ConnectionPlan') { $ResultPath = $ConnectionPath } else { $ResultPath = $probePath }
    if ($Action -eq 'ValidateTarget' -and $env:GSCODE_NSIS_TEST_SWITCH -eq '1') { $AllowConnectionChange = $true }
  }
if ($env:GSCODE_NSIS_TEST_LOG) { [IO.File]::AppendAllText($env:GSCODE_NSIS_TEST_LOG, ($Action + [Environment]::NewLine)) }
if ($env:GSCODE_NSIS_TEST_FAIL -eq 'ai-first-launch') {
  if ($Action -in @('ConnectionPlan', 'BeginConnection')) {
    Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupConnection.psm1')
    if ($Action -eq 'ConnectionPlan') {
      Write-GSCodeSetupConnection (Split-Path -Parent $PSScriptRoot) $InstallRoot $Clients $ResultPath
    } else {
      Start-GSCodeSetupConnection (Split-Path -Parent $PSScriptRoot) $InstallRoot $Clients $Transaction -AllowConnectionChange:$AllowConnectionChange -PlanPath $ResultPath
    }
    exit 0
  }
  if ($Action -eq 'PrepareWsl') {
    # 외부 프로그램 설치 구간에 AI 앱의 첫 실행이 설정 파일을 만드는 상황을 재현한다.
    $null = New-Item -ItemType Directory -Force -Path $env:CODEX_HOME, $env:CLAUDE_CONFIG_DIR
    [IO.File]::WriteAllText((Join-Path $env:CODEX_HOME 'config.toml'), '# preserve first-launch metadata')
    [IO.File]::WriteAllText((Join-Path $env:CLAUDE_CONFIG_DIR '.claude.json'), '{"firstLaunch":"preserve"}')
  }
}
if ($Action -in @('StageResume', 'ReadResume', 'ClearResume')) {
  if ($Action -eq 'StageResume' -and $env:GSCODE_NSIS_TEST_FAIL -in @('resume-stage', 'docker-installer-stage')) { exit 1 }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupResume.psm1')
  switch ($Action) {
    'StageResume' { Save-GSCodeSetupResume $SetupExe $InstallRoot $Clients $ResumeRoot $ResultPath -ShortcutPath $ShortcutPath }
    'ReadResume' { Read-GSCodeSetupResume $SetupExe $ResumeRoot $ResultPath }
    'ClearResume' { Remove-GSCodeSetupResume $ResumeRoot -ShortcutPath $ShortcutPath }
  }
  exit 0
}
if ($Action -eq 'Inspect') {
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'inspect') { exit 1 }
  $record = Join-Path $InstallRoot 'installation.json'
  $state = 'absent'; $installedClients = ''
  if (Test-Path -LiteralPath $record) {
    $state = if (Test-Path -LiteralPath (Join-Path $InstallRoot 'windows/Open-Uri.ps1')) { 'installed' } else { 'damaged' }
    $installedClients = (@((Get-Content -LiteralPath $record -Raw | ConvertFrom-Json).clients | Sort-Object -Unique) -join ',')
  }
  [IO.File]::WriteAllLines($ResultPath, @('[installation]', ('state=' + $state), 'version=0.1.0', ('clients=' + $installedClients)), [Text.Encoding]::Unicode)
}
if ($Action -eq 'ConnectionPlan') {
  $required = if ($env:GSCODE_NSIS_TEST_SWITCH -eq '1') { '1' } else { '0' }
  [IO.File]::WriteAllLines($ResultPath, @('[connection]', ('required=' + $required), 'previous=Codex: http://localhost:8080', 'next=https://new.example.org'), [Text.Encoding]::Unicode)
}
if ($env:GSCODE_NSIS_TEST_SWITCH -eq '1' -and $Action -in @('ValidateTarget','BeginConnection') -and -not $AllowConnectionChange) { exit 3 }
if ($Action -eq 'Probe') {
  if ($env:GSCODE_NSIS_TEST_PROBE_DELAY_MS) {
    $probeCount = [regex]::Matches([IO.File]::ReadAllText($env:GSCODE_NSIS_TEST_LOG), '(?m)^Probe\r?$').Count
    if ($probeCount -eq 1) { Start-Sleep -Milliseconds ([int]$env:GSCODE_NSIS_TEST_PROBE_DELAY_MS) }
  }
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'components-probe-failure') { exit 1 }
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'components-probe-empty') { exit 0 }
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'components-probe-partial') {
    [IO.File]::WriteAllLines($ResultPath, @('[tools]', 'git=detected', 'wsl=ready', 'docker=detected', 'dockerEngine=running'), [Text.Encoding]::Unicode)
    exit 0
  }
  $desktop = 'detected'
  if ($env:GSCODE_NSIS_APP_MODE) {
    $desktop = if ($env:GSCODE_NSIS_APP_MODE -eq 'present' -or ($env:GSCODE_NSIS_APP_MODE -eq 'install' -and (Test-Path -LiteralPath $env:GSCODE_NSIS_WINGET_LOG))) { 'detected' } else { 'notDetected' }
  }
  $wslState = if ($env:GSCODE_NSIS_TEST_FAIL -eq 'wsl-verify') { 'notReady' } else { 'ready' }
  $dockerState = if ($env:GSCODE_NSIS_TEST_FAIL -eq 'docker-engine') { 'notRunning' } else { 'running' }
  $dockerInstalled = 'detected'; $wingetPath = ''
  $git = 'detected'
  if ($env:GSCODE_NSIS_TEST_FAIL -in @('git-silent', 'winget-starting', 'winget-timeout', 'winget-probe-failure')) {
    $git = if (Test-Path -LiteralPath $env:GSCODE_NSIS_TEST_GIT_LOG) { 'detected' } else { 'notDetected' }
    if ($env:GSCODE_NSIS_TEST_FAIL -eq 'git-silent') { $wingetPath = $env:GSCODE_NSIS_TEST_WINGET }
  }
  if ($env:GSCODE_NSIS_TEST_FAIL -in @('docker-starting', 'docker-start-failure', 'docker-probe-failure')) { $dockerState = 'notRunning' }
  if ($env:GSCODE_NSIS_WINGET_PATH) { $wingetPath = $env:GSCODE_NSIS_WINGET_PATH }
  if ($env:GSCODE_NSIS_TEST_FAIL -like 'docker-installer-*' -or $env:GSCODE_NSIS_TEST_FAIL -like 'combined-*') {
    $wingetPath = $env:GSCODE_NSIS_TEST_WINGET
    if (-not (Test-Path -LiteralPath $env:GSCODE_NSIS_TEST_DOCKER_MARKER)) { $dockerInstalled = 'notDetected'; $dockerState = 'notRunning' }
  }
  [IO.File]::WriteAllLines($ResultPath, @('[tools]', ('git=' + $git), ('codexDesktop=' + $desktop), 'claudeDesktop=detected', ('docker=' + $dockerInstalled), ('dockerEngine=' + $dockerState), ('wsl=' + $wslState), ('wingetPath=' + $wingetPath)), [Text.Encoding]::Unicode)
}
if ($Action -eq 'StartDocker' -and $env:GSCODE_NSIS_TEST_FAIL -eq 'docker-start-failure') { exit 1 }
if ($Action -eq 'ProbeDocker') {
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'docker-probe-failure') { exit 1 }
  $attempts = [regex]::Matches([IO.File]::ReadAllText($env:GSCODE_NSIS_TEST_LOG), '(?m)^ProbeDocker\r?$').Count
  $ready = $env:GSCODE_NSIS_TEST_FAIL -ne 'docker-engine' -and ($env:GSCODE_NSIS_TEST_FAIL -ne 'docker-starting' -or $attempts -ge 3)
  [IO.File]::WriteAllLines($ResultPath, @('[docker]', ('running=' + [int]$ready)), [Text.Encoding]::Unicode)
}
if ($Action -eq 'ProbeWinget') {
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'winget-probe-failure') { exit 1 }
  $attempts = [regex]::Matches([IO.File]::ReadAllText($env:GSCODE_NSIS_TEST_LOG), '(?m)^ProbeWinget\r?$').Count
  $path = if ($env:GSCODE_NSIS_TEST_FAIL -eq 'winget-starting' -and $attempts -ge 3) { $env:GSCODE_NSIS_TEST_WINGET } else { '' }
  [IO.File]::WriteAllLines($ResultPath, @('[winget]', ('path=' + $path)), [Text.Encoding]::Unicode)
}
if ($Action -eq 'PrepareWsl') {
  if ($env:GSCODE_NSIS_TEST_FAIL -in @('wsl-reboot', 'resume-stage') -or $env:GSCODE_NSIS_TEST_FAIL -like 'combined-*') { exit 3010 }
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'wsl-cancel') { exit 1223 }
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'wsl-failure') { exit 1 }
}
if ($Action -eq 'Configure' -and ($env:GSCODE_NSIS_TEST_FAIL -eq $Client -or $env:GSCODE_NSIS_TEST_FAIL -eq 'rollback')) { exit 1 }
if ($Action -eq 'RollbackConnection' -and $env:GSCODE_NSIS_TEST_FAIL -in @('rollback','rollback-register')) { exit 1 }
if ($Action -eq 'BeginConnection') {
  $null = New-Item -ItemType Directory -Force $Transaction
  [IO.File]::WriteAllText((Join-Path $Transaction 'fixture-state'), 'recovery-fixture')
}
if ($Action -eq 'Record') {
  [IO.File]::WriteAllText((Join-Path $InstallRoot 'installation.json'), (@{clients=@($Clients.Split(','));launcherVersion='fixture'} | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
}
}
exit 0
'@
$protocol = 'Software\GSCodeInstallerTests\' + $id + '\Protocol'
$uninstall = 'Software\GSCodeInstallerTests\' + $id + '\Uninstall'
$runOnce = 'Software\GSCodeInstallerTests\' + $id + '\RunOnce'
$resumeRoot = Join-Path $fixture 'resume'
$wingetFixture = Join-Path $fixture 'winget-fixture.exe'
$dockerMarker = Join-Path $fixture 'docker-installer-started'
# 외부 설치기 진입 시 이미 재개가 등록됐는지 확인한다. 실제 설치·재부팅은 하지 않는다.
Add-Type -OutputAssembly $wingetFixture -OutputType ConsoleApplication -TypeDefinition @'
using System;
using System.IO;
using Microsoft.Win32;
public static class GSCodeWingetFixture {
  public static int Main(string[] args) {
    if (Array.IndexOf(args, "Git.Git") >= 0) {
      File.WriteAllLines(Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_GIT_LOG"), args);
      return 0;
    }
    string root = Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_RESUME");
    string expected = "\"" + Path.Combine(root, "GSCode-Setup.exe") + "\" /RESUME";
    using (var key = Registry.CurrentUser.OpenSubKey(Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_RUNONCE"))) {
      if (key == null || (string)key.GetValue("GSCodeSetupResume", "") != expected || !File.Exists(Path.Combine(root, "resume.json"))) return 99;
    }
    File.WriteAllText(Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_DOCKER_MARKER"), expected);
    File.WriteAllLines(Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_DOCKER_ARGS"), args);
    string mode = Environment.GetEnvironmentVariable("GSCODE_NSIS_TEST_FAIL");
    if (mode == "combined-required") return 3010;
    if (mode == "combined-winget-required") return unchecked((int)0x8A150109);
    if (mode == "combined-winget-before-install") return unchecked((int)0x8A15010A);
    if (mode == "combined-reboot-initiated") return 1641;
    if (mode == "combined-failure") return 1;
    if (mode == "docker-installer-restart") return 1641;
    if (mode == "docker-installer-required") return 3010;
    if (mode == "docker-installer-winget-restart") return unchecked((int)0x8A15010B);
    if (mode == "docker-installer-winget-required") return unchecked((int)0x8A150109);
    if (mode == "docker-installer-winget-before-install") return unchecked((int)0x8A15010A);
    if (mode == "docker-installer-failure") return 1;
    return 0;
  }
}
'@
if ($RealClients) {
  # 레지스트리 소유 위치만 격리하고 탐지·설정·기록은 실제 구현을 사용한다.
  $setupModule = Join-Path $payload 'windows/GSCode.Setup.psm1'
  $source = [IO.File]::ReadAllText($setupModule)
  if (-not $source.Contains('HKCU:\Software\Classes\gscode')) { throw 'Unexpected registry owner implementation' }
  [IO.File]::WriteAllText($setupModule, $source.Replace('HKCU:\Software\Classes\gscode', ('HKCU:\' + $protocol)), [Text.UTF8Encoding]::new($true))
  Import-Module $setupModule -Force
  $report = Get-GSCodeSetupReport
  if ($report.wsl -ne 'ready' -or $report.dockerEngine -ne 'running') { throw 'Real-client tests require already-running WSL2 and Docker Desktop; tests never install OS prerequisites' }
  foreach ($tool in @('git', 'codexDesktop', 'claudeDesktop')) {
    if ($report[$tool] -ne 'detected') { throw ('Real-client tests require already-installed ' + $tool) }
  }
  $null = New-Item -ItemType Directory -Path (Join-Path $fixture 'codex-home'), (Join-Path $fixture 'claude-home')
  function Quote-FixtureValue([string]$Value) { return "'" + $Value.Replace("'", "''") + "'" }
  $supportPath = Join-Path $payload 'windows/Setup-Support.ps1'
  $supportSource = [IO.File]::ReadAllText($supportPath)
  $guard = @(
    ('$expectedCodex = ' + (Quote-FixtureValue (Join-Path $fixture 'codex-home'))),
    ('$expectedClaude = ' + (Quote-FixtureValue (Join-Path $fixture 'claude-home'))),
    ('$expectedCache = ' + (Quote-FixtureValue (Join-Path $fixture 'claude-home/plugins'))),
    ('$expectedRoot = ' + (Quote-FixtureValue $target)),
    'if ($env:CODEX_HOME -ne $expectedCodex -or $env:CLAUDE_CONFIG_DIR -ne $expectedClaude -or $env:CLAUDE_CODE_PLUGIN_CACHE_DIR -ne $expectedCache) { throw "Fixture AI settings are not isolated" }',
    'if ($InstallRoot -and [IO.Path]::GetFullPath($InstallRoot) -ne $expectedRoot) { throw "Fixture install root is not isolated" }',
    'if ($Action -eq "StartDocker") { throw "Fixture must never start or install OS prerequisites" }',
    'if ($Action -eq "PrepareWsl") { Import-Module (Join-Path $PSScriptRoot "GSCode.Wsl.psm1"); if ((Get-GSCodeWslState).state -ne "ready") { throw "Fixture must never install WSL" } }'
  ) -join [Environment]::NewLine
  $anchor = '$ErrorActionPreference = ''Stop'''
  if (-not $supportSource.Contains($anchor)) { throw 'Expected support entrypoint guard location' }
  # 모든 nsExec 자식이 실제 설정 함수에 진입하기 전에 격리를 직접 검증한다.
  [IO.File]::WriteAllText($supportPath, $supportSource.Replace($anchor, ($anchor + [Environment]::NewLine + $guard)), [Text.UTF8Encoding]::new($true))
  Write-Host 'Verified fixture guard: every support child must use temporary CODEX_HOME, CLAUDE_CONFIG_DIR, plugin cache and install root'
} else {
  [IO.File]::WriteAllText((Join-Path $payload 'windows/Setup-Support.ps1'), $stub, [Text.UTF8Encoding]::new($true))
}
$configPath = Join-Path $payload 'bundle.json'
$config = Get-Content -LiteralPath $configPath -Raw -Encoding UTF8 | ConvertFrom-Json
$config.files.'windows/Setup-Support.ps1' = (Get-FileHash -LiteralPath (Join-Path $payload 'windows/Setup-Support.ps1') -Algorithm SHA256).Hash.ToLowerInvariant()
$config.files.'windows/GSCode.Setup.psm1' = (Get-FileHash -LiteralPath (Join-Path $payload 'windows/GSCode.Setup.psm1') -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 30), $utf8)
foreach ($name in @('backup', 'install', 'restore', 'uninstall')) {
  $content = [IO.File]::ReadAllText((Join-Path $build.generated ($name + '.nsh'))).Replace([string]$build.payload, $payload)
  [IO.File]::WriteAllText((Join-Path $generated ($name + '.nsh')), $content, $utf8)
}
$exe = Join-Path $fixture 'GSCode-Setup-Fixture.exe'
$fixtureSourcePath = Join-Path $fixture 'installer.nsi'
# 사용자 설치 창이 열려 있어도 테스트 전용 잠금으로 격리한다. 실제 설치 창은 닫지 않는다.
$fixtureSource = [IO.File]::ReadAllText((Join-Path $launcherRoot 'installer/GSCode-Setup.nsi'))
# 바로가기도 임시 폴더로 격리한다. 사용자 바탕화면은 테스트에서 변경하지 않는다.
$fixtureSource = '!define GS_RESUME_SHORTCUT "' + (Join-Path $fixture '설치 계속.lnk') + '"' + [Environment]::NewLine + $fixtureSource
$restartTrace = Join-Path $fixture 'restart-requests.txt'
if ($CombinedRestartOnly) {
  $trace = '  FileOpen $0 "' + $restartTrace + '" a' + [Environment]::NewLine + '  FileWrite $0 "restart$\r$\n"' + [Environment]::NewLine + '  FileClose $0'
  $fixtureSource = $fixtureSource.Replace('Function RequestRestart', ('Function RequestRestart' + [Environment]::NewLine + $trace))
}
$fixtureSource = $fixtureSource.Replace('ExecShell "open" "https://aka.ms/getwinget"', 'DetailPrint "Fixture App Installer registration"')
$fixtureSource = $fixtureSource.Replace('!define GS_PREREQUISITE_WAIT_MS 300000', '!define GS_PREREQUISITE_WAIT_MS 10000').Replace('!define GS_PREREQUISITE_POLL_MS 2000', '!define GS_PREREQUISITE_POLL_MS 20')
if ($ComponentsOnly) { $fixtureSource = $fixtureSource.Replace('/TIMEOUT=180000', '/TIMEOUT=5000') }
[IO.File]::WriteAllText($fixtureSourcePath, $fixtureSource, [Text.UTF8Encoding]::new($true))
if ($DesktopAppsOnly) {
  # 실제 NSIS의 ExecWait를 실행하되 winget만 인수·종료 코드 기록기로 대체한다.
  # 사용자 앱 설치·제거와 실제 Microsoft Store 접근은 하지 않는다.
  $wingetFixture = Join-Path $fixture 'fixture-winget.exe'
  Add-Type -OutputAssembly $wingetFixture -OutputType ConsoleApplication -TypeDefinition @'
using System;
using System.IO;
public static class WingetFixture {
  public static int Main(string[] args) {
    File.WriteAllLines(Environment.GetEnvironmentVariable("GSCODE_NSIS_WINGET_LOG"), args);
    switch (Environment.GetEnvironmentVariable("GSCODE_NSIS_APP_MODE")) {
      case "cancel": return 1223;
      case "winget-failed": return 1;
      case "reboot": return 3010;
      case "reboot-required": return unchecked((int)0x8A150109);
      case "reboot-before-install": return unchecked((int)0x8A15010A);
      default: return 0;
    }
  }
}
'@
}
& $MakensisPath /V2 ('/DGS_ICON=' + (Join-Path $launcherRoot '../../deployment/frontend/public/favicon.ico')) ('/DGS_PAYLOAD=' + $payload) ('/DGS_GENERATED=' + $generated) ('/DGS_OUTPUT=' + $exe) ('/DGS_VERSION=' + $config.launcherVersion) ('/DGS_RECOVERY_ROOT=' + (Join-Path $fixture 'recovery')) ('/DGS_PROTOCOL_KEY=' + $protocol) ('/DGS_UNINSTALL_KEY=' + $uninstall) ('/DGS_RUNONCE_KEY=' + $runOnce) ('/DGS_RESUME_ROOT=' + $resumeRoot) ('/DGS_SETUP_MUTEX=Local\GSCodeInstallerTests-' + $id) $fixtureSourcePath
if ($LASTEXITCODE -ne 0) { throw 'Fixture compilation failed' }

# 배포 설치기에 테스트 스위치를 넣지 않고, 복사한 소스에서 등록 직후 실패를 주입한다.
$faultSource = $fixtureSource
$anchor = '  WriteRegDWORD HKCU "${GS_UNINSTALL_KEY}" "NoRepair" 1'
if (-not $faultSource.Contains($anchor)) { throw 'Registration fault anchor missing' }
$faultSource = $faultSource.Replace($anchor, ($anchor + [Environment]::NewLine + '  SetErrors'))
$faultScript = Join-Path $fixture 'registration-failure.nsi'
[IO.File]::WriteAllText($faultScript, $faultSource, [Text.UTF8Encoding]::new($true))
$faultExe = Join-Path $fixture 'GSCode-Setup-Failure.exe'
& $MakensisPath /V2 ('/DGS_ICON=' + (Join-Path $launcherRoot '../../deployment/frontend/public/favicon.ico')) ('/DGS_PAYLOAD=' + $payload) ('/DGS_GENERATED=' + $generated) ('/DGS_OUTPUT=' + $faultExe) /DGS_VERSION=9.9.9 ('/DGS_RECOVERY_ROOT=' + (Join-Path $fixture 'recovery')) ('/DGS_PROTOCOL_KEY=' + $protocol) ('/DGS_UNINSTALL_KEY=' + $uninstall) ('/DGS_RUNONCE_KEY=' + $runOnce) ('/DGS_RESUME_ROOT=' + $resumeRoot) ('/DGS_SETUP_MUTEX=Local\GSCodeInstallerTests-' + $id) $faultScript
if ($LASTEXITCODE -ne 0) { throw 'Failure fixture compilation failed' }

function Run-Installer([string]$File, [string]$Arguments, [string]$FailClient = '', [string]$AppMode = '') {
  [IO.File]::WriteAllText((Join-Path $fixture 'actions.log'), '')
  if ($CombinedRestartOnly) { [IO.File]::WriteAllText($restartTrace, '') }
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $File
  $start.Arguments = $Arguments
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.WorkingDirectory = $fixture
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_FAIL'] = $FailClient
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_LOG'] = Join-Path $fixture 'actions.log'
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_ERROR'] = Join-Path $fixture 'support-errors.log'
  $start.EnvironmentVariables['GSCODE_NSIS_APP_MODE'] = $AppMode
  $start.EnvironmentVariables['GSCODE_NSIS_WINGET_LOG'] = Join-Path $fixture 'winget-arguments.txt'
  if ($DesktopAppsOnly) {
    $start.EnvironmentVariables['GSCODE_NSIS_WINGET_PATH'] = if ($AppMode -eq 'start-failed') { Join-Path $fixture 'missing-winget.exe' } else { $wingetFixture }
  }
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_WINGET'] = $wingetFixture
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_DOCKER_MARKER'] = $dockerMarker
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_DOCKER_ARGS'] = Join-Path $fixture 'docker-arguments.txt'
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_RUNONCE'] = $runOnce
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_RESUME'] = $resumeRoot
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_GIT_LOG'] = Join-Path $fixture 'git-arguments.txt'
  if ($RealClients -or $FailClient -eq 'ai-first-launch') {
    $start.EnvironmentVariables['CODEX_HOME'] = Join-Path $fixture 'codex-home'
    $start.EnvironmentVariables['CLAUDE_CONFIG_DIR'] = Join-Path $fixture 'claude-home'
    $start.EnvironmentVariables['CLAUDE_CODE_PLUGIN_CACHE_DIR'] = Join-Path $fixture 'claude-home/plugins'
    foreach ($name in @('CODEX_CA_CERTIFICATE', 'SSL_CERT_FILE', 'NODE_EXTRA_CA_CERTS', 'OPENAI_API_KEY', 'ANTHROPIC_API_KEY', 'CLAUDE_CODE_OAUTH_TOKEN')) { $start.EnvironmentVariables[$name] = '' }
  }
  $process = [Diagnostics.Process]::Start($start)
  try {
    if (-not $process.WaitForExit(180000)) { $process.Kill(); throw 'Installer fixture timed out' }
    return $process.ExitCode
  } finally { $process.Dispose() }
}
function Assert-Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Assert-RegisteredExecutable {
  $command = (Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol + '\shell\open\command')).'(default)'
  $match = [regex]::Match($command, '^"([^"]+)"')
  Assert-Equal $match.Success $true
  Assert-Equal $match.Groups[1].Value (Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe')
  Assert-Equal ([IO.File]::Exists($match.Groups[1].Value)) $true
}
if ($DesktopAppsOnly) {
  foreach ($mode in @('present','install','not-installed','cancel','winget-failed','start-failed','reboot','reboot-required','reboot-before-install')) {
    $target = Join-Path $fixture ('desktop-' + $mode)
    $wingetLog = Join-Path $fixture 'winget-arguments.txt'
    if (Test-Path -LiteralPath $wingetLog) { [IO.File]::Delete($wingetLog) }
    $code = Run-Installer $exe ('/S /D=' + $target) '' $mode
    $success = $mode -in @('present','install')
    Assert-Equal $code $(if ($success) { 0 } elseif ($mode -like 'reboot*') { 3010 } else { 1 })
    Assert-Equal (Test-Path -LiteralPath $wingetLog) ($mode -notin @('present','start-failed'))
    if (Test-Path -LiteralPath $wingetLog) {
      $arguments = [IO.File]::ReadAllLines($wingetLog)
      Assert-Equal ($arguments -join ' ') 'install --id 9PLM9XGG6VKS --exact --source msstore --silent --accept-source-agreements --accept-package-agreements --no-upgrade'
      Assert-Equal ($arguments -contains '--scope') $false
    }
    $actions = [IO.File]::ReadAllLines((Join-Path $fixture 'actions.log'))
    if ($mode -eq 'present') {
      Assert-Equal (@($actions | Where-Object { $_ -eq 'Probe' }).Count -le 3) $true
      Write-Host 'PASS 기존 Git·AI 앱 재사용 시 WSL·Docker 전체 조회 반복 방지'
    }
    Assert-Equal ($actions -contains 'Configure') $success
    Assert-Equal ($actions -contains 'DownloadCodex') $false
    if ($mode -like 'reboot*') {
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).GSCodeSetupResume) ('"' + (Join-Path $resumeRoot 'GSCode-Setup.exe') + '" /RESUME')
      Assert-Equal (Test-Path -LiteralPath (Join-Path $resumeRoot 'resume.json')) $true
    }
    if ($success) { Assert-Equal (Run-Installer (Join-Path $target 'Uninstall.exe') ('/S _?=' + $target)) 0 }
    Write-Host ('PASS native app-only installer: ' + $mode)
  }
  Write-Host ('Fixture: ' + $fixture)
  exit 0
}
if ($AutoPrerequisitesOnly) {
  foreach ($case in @(@('docker-starting', 0), @('docker-engine', 1), @('docker-start-failure', 1), @('docker-probe-failure', 1), @('git-silent', 0), @('winget-starting', 0), @('winget-timeout', 1), @('winget-probe-failure', 1))) {
    $target = Join-Path $fixture ('automatic-' + $case[0])
    $gitLog = Join-Path $fixture 'git-arguments.txt'
    if (Test-Path -LiteralPath $gitLog) { Remove-Item -LiteralPath $gitLog }
    Assert-Equal (Run-Installer $exe ('/S /D=' + $target) $case[0]) $case[1]
    $actions = [IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))
    Assert-Equal ([bool]($actions -match '(?m)^Configure\r?$')) ($case[1] -eq 0)
    Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'installation.json')) ($case[1] -eq 0)
    if ($case[0] -eq 'docker-starting') {
      Assert-Equal ([regex]::Matches($actions, '(?m)^ProbeDocker\r?$').Count -ge 3) $true
      Assert-Equal ([regex]::Matches($actions, '(?m)^StartDocker\r?$').Count) 1
    }
    if ($case[0] -eq 'winget-starting') { Assert-Equal ([regex]::Matches($actions, '(?m)^ProbeWinget\r?$').Count -ge 3) $true }
    if ($case[0] -in @('git-silent', 'winget-starting')) {
      $arguments = [IO.File]::ReadAllLines($gitLog)
      Assert-Equal ($arguments -contains '--silent') $true
      Assert-Equal ($arguments -contains '--interactive') $false
      Assert-Equal $arguments[([Array]::IndexOf($arguments, '--scope') + 1)] 'user'
    }
    if ($case[0] -in @('docker-engine', 'docker-probe-failure')) {
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).GSCodeSetupResume) ('"' + (Join-Path $resumeRoot 'GSCode-Setup.exe') + '" /RESUME')
    }
    if ($case[0] -eq 'docker-start-failure') {
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).PSObject.Properties.Name -contains 'GSCodeSetupResume') $false
    }
    if ($case[1] -eq 0) { Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0 }
    Write-Host ('PASS native prerequisite automation: ' + $case[0])
  }
  Write-Host ('8 native prerequisite automation scenarios passed; fixtures: ' + $fixture)
  exit 0
}
$null = New-Item -ItemType Directory -Path (Join-Path $target 'workspaces/plan'), (Join-Path $target 'projects/sample')
[IO.File]::WriteAllText((Join-Path $target 'workspaces/plan/PLAN.md'), 'preserve-plan')
[IO.File]::WriteAllText((Join-Path $target 'projects/sample/main.ts'), 'preserve-code')
[IO.File]::WriteAllText((Join-Path $target 'user-note.txt'), 'preserve-note')
$argsText = '/S /D=' + $target
if ($CombinedRestartOnly) {
  foreach ($case in @(@('combined-success',3010),@('combined-required',3010),@('combined-winget-required',3010),@('combined-winget-before-install',3010),@('combined-failure',1),@('combined-reboot-initiated',1641))) {
    if (Test-Path -LiteralPath $dockerMarker) { Remove-Item -LiteralPath $dockerMarker }
    Assert-Equal (Run-Installer $exe $argsText $case[0]) $case[1]
    Assert-Equal (Test-Path -LiteralPath $dockerMarker) $true
    $actions = [IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))
    Assert-Equal ($actions -match '(?m)^PrepareWsl\r?$') $true
    Assert-Equal ($actions -match '(?m)^(Configure|StartDocker|ProbeDocker)\r?$') $false
    Assert-Equal ([regex]::Matches([IO.File]::ReadAllText($restartTrace), 'restart').Count) $(if ($case[1] -eq 3010) { 1 } else { 0 })
    $arguments = [IO.File]::ReadAllLines((Join-Path $fixture 'docker-arguments.txt'))
    Assert-Equal ($arguments -contains '--silent') $true
    Assert-Equal ($arguments -contains '--interactive') $false
    Assert-Equal $arguments[([Array]::IndexOf($arguments, '--override') + 1)] 'install --quiet --backend=wsl-2 --no-windows-containers'
    if ($case[1] -in @(3010,1641)) {
      Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture '설치 계속.lnk')) $true
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).GSCodeSetupResume) ('"' + (Join-Path $resumeRoot 'GSCode-Setup.exe') + '" /RESUME')
      Assert-Equal (Run-Installer (Join-Path $resumeRoot 'GSCode-Setup.exe') '/S /RESUME') 0
      Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture '설치 계속.lnk')) $false
      Assert-Equal ([IO.File]::ReadAllText($restartTrace)) ''
      Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
    }
    Write-Host ('PASS WSL 재부팅 보류·Docker 설치 시도·종료 코드·재개: ' + $case[0])
  }
  Write-Host ('6 combined runtime restart scenarios passed; fixtures: ' + $fixture)
  exit 0
}
if ($ComponentsOnly) {
  Write-Host ('Component UI fixture: ' + $fixture)
  exit 0
}
if ($FirstInstallOnly -or (-not $RealClients -and -not $RecoveryOnly -and -not $ConnectionOnly -and -not $ResumeOnly)) {
  Assert-Equal (Run-Installer $exe $argsText 'ai-first-launch') 0
  $codexFirstConfig = Join-Path $fixture 'codex-home/config.toml'
  $claudeFirstConfig = Join-Path $fixture 'claude-home/.claude.json'
  Assert-Equal ([IO.File]::ReadAllText($codexFirstConfig)) '# preserve first-launch metadata'
  Assert-Equal ([IO.File]::ReadAllText($claudeFirstConfig)) '{"firstLaunch":"preserve"}'
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'installation.json')) $true
  Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
  Assert-Equal ([IO.File]::ReadAllText($claudeFirstConfig)) '{"firstLaunch":"preserve"}'
  Write-Host 'PASS 처음 실행한 AI가 설정을 생성해도 백업 직전 계획 갱신·설치 성공·기존 메타데이터 보존'
}
if ($FirstInstallOnly) {
  Write-Host ('NSIS first-install scenarios passed; fixtures: ' + $fixture)
  exit 0
}
if ($RecoveryOnly) {
  if ($RealClients) { throw 'RecoveryOnly uses stub AI operations' }
  Assert-Equal (Run-Installer $exe $argsText) 0
  $runtime=Join-Path $target 'windows/Open-Uri.ps1'
  [IO.File]::WriteAllText($runtime,'previous-runtime')
  Assert-Equal (Run-Installer $exe $argsText 'rollback') 1
  Assert-Equal ([IO.File]::ReadAllText($runtime)) ([IO.File]::ReadAllText((Join-Path $payload 'windows/Open-Uri.ps1')))
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log')).Contains('RollbackConnection')) $true
  $recovery=@(Get-ChildItem -LiteralPath (Join-Path $fixture 'recovery') -Recurse -File -Filter 'fixture-state')
  Assert-Equal $recovery.Count 1
  Assert-Equal ([IO.File]::ReadAllText($recovery[0].FullName)) 'recovery-fixture'
  Write-Host 'PASS NSIS rollback conflict retains installed files and preserves isolated recovery backup'
  Set-ItemProperty -LiteralPath ('HKCU:\' + $uninstall) -Name DisplayName -Value 'previous-display-name'
  [IO.File]::WriteAllText($runtime,'previous-runtime')
  Assert-Equal (Run-Installer $faultExe $argsText 'rollback-register') 1
  Assert-Equal ([IO.File]::ReadAllText($runtime)) ([IO.File]::ReadAllText((Join-Path $payload 'windows/Open-Uri.ps1')))
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $uninstall)).DisplayName) 'previous-display-name'
  Write-Host 'PASS Windows registration restores even when AI rollback conflicts'

  Write-Host ('Fixture: '+$fixture)
  exit 0
}

if ($RealClients) {
  # 실제 AI 설정 후 Windows 등록 실패를 주입해 두 AI 등록도 복원되는지 검사한다.
  Assert-Equal (Run-Installer $faultExe $argsText) 1
  # 관계없는 사용자 설정은 남아도 된다. GSCode 등록이 없어야 한다.
  $codexConfig = Join-Path $fixture 'codex-home/config.toml'
  if (Test-Path -LiteralPath $codexConfig) { Assert-Equal ([IO.File]::ReadAllText($codexConfig).Contains('gscode-start')) $false }
  $claudeConfig = Join-Path $fixture 'claude-home/.claude.json'
  if (Test-Path -LiteralPath $claudeConfig) {
    $json = Get-Content -Raw -Encoding UTF8 $claudeConfig | ConvertFrom-Json
    if ($json.PSObject.Properties['mcpServers']) { Assert-Equal ([bool]$json.mcpServers.PSObject.Properties['gscode-start-claude']) $false }
  }
  $claudeMarkets = Join-Path $fixture 'claude-home/plugins/known_marketplaces.json'
  if (Test-Path -LiteralPath $claudeMarkets) {
    $json = Get-Content -Raw -Encoding UTF8 $claudeMarkets | ConvertFrom-Json
    Assert-Equal ([bool]$json.PSObject.Properties['gscode-start-claude']) $false
  }
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
  Write-Host 'PASS 실제 두 AI 설정 후 등록 실패 시 AI 설정·파일·레지스트리 복원'
  Assert-Equal (Run-Installer $exe $argsText) 0
  $record = Get-Content -LiteralPath (Join-Path $target 'installation.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  Assert-Equal ($record.clients -join ',') 'claude,codex'
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'ready.json')) $true
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'ready-claude.json')) $true
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).GSCodeOwner) $target
  Assert-RegisteredExecutable
  Write-Host 'PASS 실제 NSIS + 두 AI 앱 설정 신규 설치'
  Assert-Equal (Run-Installer $exe $argsText) 0
  Write-Host 'PASS 실제 NSIS + 두 AI 앱 설정 복구·재설치'
  Assert-Equal (Run-Installer (Join-Path $target 'Uninstall.exe') ('/S _?=' + $target)) 0
  Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'projects/sample/main.ts'))) 'preserve-code'
  Write-Host 'PASS 실제 제거와 PLAN·프로젝트 보존'
  Write-Host ('4 real-client NSIS scenarios passed; fixtures: ' + $fixture)
  exit 0
}
if (-not $ConnectionOnly) {
  foreach ($case in @(@('wsl-cancel', 1223), @('wsl-failure', 1), @('wsl-verify', 1), @('docker-engine', 1))) {
    Assert-Equal (Run-Installer $exe $argsText $case[0]) $case[1]
    Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
    Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
    $actions = [IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))
    if ($actions -match '(?m)^(Configure|Record)\r?$') { throw 'Prerequisite failure must not change AI settings' }
    if ($case[0] -eq 'docker-engine') {
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).PSObject.Properties.Name -contains 'GSCodeSetupResume') $true
      Assert-Equal (Run-Installer $exe $argsText) 0
      Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
    }
  }
  Write-Host 'PASS WSL 권한 취소·설치 실패·재검증 실패와 Docker 엔진 미준비에서 연결 설정 전 중단'
  Assert-Equal (Run-Installer $exe $argsText 'resume-stage') 3010
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).PSObject.Properties.Name -contains 'GSCodeSetupResume') $false
  Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
  Write-Host 'PASS 재개 파일 보관 실패 시 자동 실행 등록·도우미 설치 전 중단'

  [IO.File]::WriteAllText((Join-Path $target 'installation.json'), '{"clients":["codex"]}')
  $download = Join-Path $fixture 'download.exe'
  Copy-Item -LiteralPath $exe -Destination $download
  Assert-Equal (Run-Installer $download $argsText 'wsl-reboot') 3010
  $resumeExe = Join-Path $resumeRoot 'GSCode-Setup.exe'
  $resumeState = Join-Path $resumeRoot 'resume.json'
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).GSCodeSetupResume) ('"' + $resumeExe + '" /RESUME')
  Assert-Equal ((Get-FileHash -LiteralPath $resumeExe).Hash) ((Get-FileHash -LiteralPath $exe).Hash)
  Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
  Remove-Item -LiteralPath $download
  # 다음 로그인은 보관한 EXE를 실행한다. 이전 설치 기록보다 재부팅 전 선택을 우선한다.
  [IO.File]::WriteAllText((Join-Path $target 'installation.json'), '{"clients":["claude"]}')
  Assert-Equal (Run-Installer $resumeExe '/S /RESUME' 'claude') 0
  Assert-Equal (((Get-Content -LiteralPath (Join-Path $target 'installation.json') -Raw | ConvertFrom-Json).clients) -join ',') 'codex'
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).GSCodeOwner) $target
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).PSObject.Properties.Name -contains 'GSCodeSetupResume') $false
  Assert-Equal (Test-Path -LiteralPath $resumeState) $false
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
  Write-Host 'PASS 격리 RunOnce 등록·원본 삭제 후 재개·설치 위치/AI 선택 복원·완료 후 등록 정리'
  Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0

  foreach ($case in @(@('docker-installer-stage', 1), @('docker-installer-failure', 1), @('docker-installer-restart', 1641), @('docker-installer-required', 3010), @('docker-installer-winget-restart', 1641), @('docker-installer-winget-required', 3010), @('docker-installer-winget-before-install', 3010), @('docker-installer-success', 0))) {
    if (Test-Path -LiteralPath $dockerMarker) { Remove-Item -LiteralPath $dockerMarker }
    Assert-Equal (Run-Installer $exe $argsText $case[0]) $case[1]
    Assert-Equal (Test-Path -LiteralPath $dockerMarker) ($case[0] -ne 'docker-installer-stage')
    if ($case[1] -in @(1641, 3010)) {
      Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).GSCodeSetupResume) ('"' + $resumeExe + '" /RESUME')
      Assert-Equal (Run-Installer $resumeExe '/S /RESUME') 0
    }
    Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $runOnce)).PSObject.Properties.Name -contains 'GSCodeSetupResume') $false
    if ($case[1] -in @(0, 1641, 3010)) { Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0 }
  }
  Write-Host 'PASS Docker 실행 전 등록·준비 실패 시 미실행·3010/1641/WinGet 재부팅 HRESULT 후 재개·성공/실패 등록 정리'
}
if ($ResumeOnly) {
  Write-Host ('NSIS restart/resume scenarios passed; fixtures: ' + $fixture)
  exit 0
}
$env:GSCODE_NSIS_TEST_SWITCH = '1'
try {
  Assert-Equal (Run-Installer $exe $argsText) 0
  $runtimePath = Join-Path $target 'windows/Open-Uri.ps1'
  Assert-Equal (Test-Path -LiteralPath $runtimePath) $true
  $runtimeHash = (Get-FileHash -LiteralPath $runtimePath).Hash
  Write-Host 'PASS 별도 서버 변경 확인 없이 설치 파일의 연결 설정으로 업데이트'
  Assert-Equal (Run-Installer $exe $argsText 'claude') 1
  Assert-Equal (Get-FileHash -LiteralPath $runtimePath).Hash $runtimeHash
  Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).GSCodeOwner) $target
  if ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log')) -notmatch '(?m)^RollbackConnection\r?$') { throw 'Connection failure did not restore settings' }
  Write-Host 'PASS 자동 연결 업데이트 실패 시 이전 도우미·등록·설정 복구'
  Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'projects/sample/main.ts'))) 'preserve-code'
  Write-Host 'PASS 자동 업데이트 후 제거에서도 PLAN·프로젝트 보존'
} finally {
  $env:GSCODE_NSIS_TEST_SWITCH = ''
}
if ($ConnectionOnly) {
  Write-Host ('3 automatic connection NSIS scenarios passed; fixtures: ' + $fixture)
  exit 0
}

Assert-Equal (Run-Installer $faultExe $argsText) 1
Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $uninstall)) $false
Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'Uninstall.exe')) $false
Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
Write-Host 'PASS 신규 설치 등록 실패 시 실행 주소·제거 목록·파일 정리'

Assert-Equal (Run-Installer $exe $argsText) 0
Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $true
Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).GSCodeOwner) $target
Assert-RegisteredExecutable
Write-Host 'PASS 실제 NSIS 설치 실행과 격리한 실행 주소 등록'

$oldVersion = (Get-ItemProperty -LiteralPath ('HKCU:\' + $uninstall)).DisplayVersion
Set-ItemProperty -LiteralPath ('HKCU:\' + $uninstall) -Name DisplayName -Value 'previous-name'
Set-ItemProperty -LiteralPath ('HKCU:\' + $protocol) -Name '(default)' -Value 'previous-protocol'
$oldUninstallerHash = (Get-FileHash -LiteralPath (Join-Path $target 'Uninstall.exe')).Hash
Assert-Equal (Run-Installer $faultExe $argsText) 1
Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $uninstall)).DisplayVersion) $oldVersion
Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $uninstall)).DisplayName) 'previous-name'
Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).'(default)') 'previous-protocol'
Assert-Equal ((Get-FileHash -LiteralPath (Join-Path $target 'Uninstall.exe')).Hash) $oldUninstallerHash
Assert-RegisteredExecutable
Write-Host 'PASS 갱신 등록 실패 시 이전 버전·제거 정보·실행 주소·제거 파일 복원'

$runtime = Join-Path $target 'windows/Open-Uri.ps1'
[IO.File]::WriteAllText($runtime, 'old-runtime-marker')
Assert-Equal (Run-Installer $exe $argsText 'claude') 1
Assert-Equal ([IO.File]::ReadAllText($runtime)) 'old-runtime-marker'
Assert-Equal ((Get-ItemProperty -LiteralPath ('HKCU:\' + $protocol)).GSCodeOwner) $target
Write-Host 'PASS 두 번째 AI 설정 실패 시 기존 도우미 파일·등록 복구'

Assert-Equal (Run-Installer $exe $argsText) 0
Assert-Equal ([IO.File]::ReadAllText($runtime)) ([IO.File]::ReadAllText((Join-Path $payload 'windows/Open-Uri.ps1')))
Write-Host 'PASS 실패 뒤 재설치와 도우미 갱신'

Assert-Equal (Run-Installer $exe $argsText 'rollback') 1
Assert-Equal ([IO.File]::ReadAllText($runtime)) ([IO.File]::ReadAllText((Join-Path $payload 'windows/Open-Uri.ps1')))
Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log')).Contains('RollbackConnection')) $true
Write-Host 'PASS AI 복원 충돌·실패 시 새 도우미 파일을 유지해 마켓 경로 손상 방지'


$recordPath = Join-Path $target 'installation.json'
[IO.File]::WriteAllText($recordPath, '{"clients":["codex"]}')
Assert-Equal (Run-Installer $exe $argsText 'claude') 0
Assert-Equal (((Get-Content -LiteralPath $recordPath -Raw | ConvertFrom-Json).clients) -join ',') 'codex'
Write-Host 'PASS 기존 AI 선택을 복구 기본값으로 유지'

Remove-Item -LiteralPath $runtime
Assert-Equal (Run-Installer $exe $argsText) 0
Assert-Equal (Test-Path -LiteralPath $runtime) $true
Write-Host 'PASS 도우미 파일 누락 상태에서 복구'

Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))) ('Inspect' + [Environment]::NewLine + 'ValidateRemoval' + [Environment]::NewLine)
Assert-Equal (Test-Path -LiteralPath $runtime) $false
Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'projects/sample/main.ts'))) 'preserve-code'
Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'user-note.txt'))) 'preserve-note'
Write-Host 'PASS 제거 시 사용자 PLAN·프로젝트·임의 파일 보존'

Assert-Equal (Run-Installer $exe $argsText 'inspect') 1
Assert-Equal (Test-Path -LiteralPath $runtime) $false
Write-Host 'PASS 설치 상태 확인 실패를 미설치로 처리하지 않음'

Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 1
Assert-Equal (Run-Installer $exe $argsText) 0

# 이전 ZIP 설치에는 Windows 제거 목록이 없다. 없는 키를 실패로 표시하면 안 된다.
[Microsoft.Win32.Registry]::CurrentUser.DeleteSubKeyTree($uninstall, $false)
Assert-Equal (Run-Installer $exe ('/S /MAINTENANCE=remove /D=' + $target)) 0
Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'projects/sample/main.ts'))) 'preserve-code'
Write-Host 'PASS 이전 ZIP 설치처럼 Windows 제거 목록이 없어도 제거 성공'

Assert-Equal (Run-Installer $exe $argsText) 0
[IO.File]::WriteAllText((Join-Path $target 'windows/Setup-Support.ps1'), 'damaged-support-script')
Assert-Equal (Run-Installer (Join-Path $target 'Uninstall.exe') ('/S _?=' + $target)) 0
Assert-Equal (Test-Path -LiteralPath $runtime) $false
Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
Write-Host 'PASS 제거 후 재설치와 손상된 설치의 Windows 제거'
Write-Host ('20 NSIS scenarios passed; fixtures: ' + $fixture)
