param([Parameter(Mandatory)][string]$MakensisPath, [switch]$RealClients, [switch]$RecoveryOnly, [switch]$DesktopAppsOnly, [switch]$ConnectionOnly)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'Windows is required for native NSIS tests' }
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$build = Get-Content -LiteralPath (Join-Path $launcherRoot 'build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$id = [Guid]::NewGuid().ToString('N')
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-nsis-test-' + $id)
$payload = Join-Path $fixture 'payload'
$generated = Join-Path $fixture 'generated'
$target = Join-Path $fixture 'installed'
$null = New-Item -ItemType Directory -Path $fixture, $generated, $target
Copy-Item -LiteralPath $build.payload -Destination $payload -Recurse
$utf8 = [Text.UTF8Encoding]::new($false)
$stub = @'
param($Action, $InstallRoot, $ResultPath, $Client, $Clients, $Transaction, [switch]$AllowConnectionChange)
$ErrorActionPreference = 'Stop'
if ($env:GSCODE_NSIS_TEST_LOG) { [IO.File]::AppendAllText($env:GSCODE_NSIS_TEST_LOG, ($Action + [Environment]::NewLine)) }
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
  $desktop = 'detected'
  if ($env:GSCODE_NSIS_APP_MODE) {
    $desktop = if ($env:GSCODE_NSIS_APP_MODE -eq 'present' -or ($env:GSCODE_NSIS_APP_MODE -eq 'install' -and (Test-Path -LiteralPath $env:GSCODE_NSIS_STORE_LOG))) { 'detected' } else { 'notDetected' }
  }
  $wslState = if ($env:GSCODE_NSIS_TEST_FAIL -eq 'wsl-verify') { 'notReady' } else { 'ready' }
  $dockerState = if ($env:GSCODE_NSIS_TEST_FAIL -eq 'docker-engine') { 'notRunning' } else { 'running' }
  [IO.File]::WriteAllLines($ResultPath, @('[tools]', 'git=detected', ('codexDesktop=' + $desktop), 'claudeDesktop=detected', 'docker=detected', ('dockerEngine=' + $dockerState), ('wsl=' + $wslState), 'wingetPath='), [Text.Encoding]::Unicode)
}
if ($Action -eq 'PrepareWsl') {
  if ($env:GSCODE_NSIS_TEST_FAIL -eq 'wsl-reboot') { exit 3010 }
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
exit 0
'@
$protocol = 'Software\GSCodeInstallerTests\' + $id + '\Protocol'
$uninstall = 'Software\GSCodeInstallerTests\' + $id + '\Uninstall'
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
$fixtureSourcePath = Join-Path $launcherRoot 'installer/GSCode-Setup.nsi'
if ($DesktopAppsOnly) {
  # Store를 실제로 열거나 앱을 제거하지 않는다. 복사한 NSIS의 OS 호출만 기록기로 바꾼다.
  $source = [IO.File]::ReadAllText($fixtureSourcePath)
  $storeCall = [regex]::Match($source, 'ExecShell "open" "(ms-windows-store:[^"]+)"')
  if (-not $storeCall.Success) { throw 'Store invocation anchor missing' }
  $recorder = @('ReadEnvStr $R7 "GSCODE_NSIS_STORE_LOG"', 'FileOpen $R8 $R7 w', ('FileWrite $R8 "' + $storeCall.Groups[1].Value + '"'), 'FileClose $R8', 'ReadEnvStr $R9 "GSCODE_NSIS_APP_MODE"', 'StrCmp $R9 "store-failed" 0 +2', 'SetErrors') -join [Environment]::NewLine
  $source = $source.Replace($storeCall.Value, $recorder)
  $cancelSource = Join-Path $fixture 'desktop-cancel.nsi'
  [IO.File]::WriteAllText($cancelSource, $source, [Text.UTF8Encoding]::new($true))
  $cancelExe = Join-Path $fixture 'GSCode-Desktop-Cancel.exe'
  & $MakensisPath /V2 ('/DGS_ICON=' + (Join-Path $launcherRoot '../../deployment/frontend/public/favicon.ico')) ('/DGS_PAYLOAD=' + $payload) ('/DGS_GENERATED=' + $generated) ('/DGS_OUTPUT=' + $cancelExe) ('/DGS_VERSION=' + $config.launcherVersion) ('/DGS_PROTOCOL_KEY=' + $protocol) ('/DGS_UNINSTALL_KEY=' + $uninstall) $cancelSource
  if ($LASTEXITCODE -ne 0) { throw 'Cancel fixture compilation failed' }
  # 테스트의 확인 선택만 자동화한다. 배포 소스의 기본 취소는 유지된다.
  $source = [regex]::Replace($source, '(?m)^(\s*MessageBox MB_OKCANCEL\|MB_ICONINFORMATION "[^\r\n]*Microsoft Store[^\r\n]+) /SD IDCANCEL IDOK \+3\r?$', '${1} /SD IDOK IDOK +3')
  $fixtureSourcePath = Join-Path $fixture 'desktop-installed.nsi'
  [IO.File]::WriteAllText($fixtureSourcePath, $source, [Text.UTF8Encoding]::new($true))
}
& $MakensisPath /V2 ('/DGS_ICON=' + (Join-Path $launcherRoot '../../deployment/frontend/public/favicon.ico')) ('/DGS_PAYLOAD=' + $payload) ('/DGS_GENERATED=' + $generated) ('/DGS_OUTPUT=' + $exe) ('/DGS_VERSION=' + $config.launcherVersion) ('/DGS_RECOVERY_ROOT=' + (Join-Path $fixture 'recovery')) ('/DGS_PROTOCOL_KEY=' + $protocol) ('/DGS_UNINSTALL_KEY=' + $uninstall) $fixtureSourcePath
if ($LASTEXITCODE -ne 0) { throw 'Fixture compilation failed' }

# 배포 설치기에 테스트 스위치를 넣지 않고, 복사한 소스에서 등록 직후 실패를 주입한다.
$faultSource = [IO.File]::ReadAllText((Join-Path $launcherRoot 'installer/GSCode-Setup.nsi'))
$anchor = '  WriteRegDWORD HKCU "${GS_UNINSTALL_KEY}" "NoRepair" 1'
if (-not $faultSource.Contains($anchor)) { throw 'Registration fault anchor missing' }
$faultSource = $faultSource.Replace($anchor, ($anchor + [Environment]::NewLine + '  SetErrors'))
$faultScript = Join-Path $fixture 'registration-failure.nsi'
[IO.File]::WriteAllText($faultScript, $faultSource, [Text.UTF8Encoding]::new($true))
$faultExe = Join-Path $fixture 'GSCode-Setup-Failure.exe'
& $MakensisPath /V2 ('/DGS_ICON=' + (Join-Path $launcherRoot '../../deployment/frontend/public/favicon.ico')) ('/DGS_PAYLOAD=' + $payload) ('/DGS_GENERATED=' + $generated) ('/DGS_OUTPUT=' + $faultExe) /DGS_VERSION=9.9.9 ('/DGS_RECOVERY_ROOT=' + (Join-Path $fixture 'recovery')) ('/DGS_PROTOCOL_KEY=' + $protocol) ('/DGS_UNINSTALL_KEY=' + $uninstall) $faultScript
if ($LASTEXITCODE -ne 0) { throw 'Failure fixture compilation failed' }

function Run-Installer([string]$File, [string]$Arguments, [string]$FailClient = '', [string]$AppMode = '') {
  [IO.File]::WriteAllText((Join-Path $fixture 'actions.log'), '')
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $File
  $start.Arguments = $Arguments
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.WorkingDirectory = $fixture
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_FAIL'] = $FailClient
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_LOG'] = Join-Path $fixture 'actions.log'
  $start.EnvironmentVariables['GSCODE_NSIS_APP_MODE'] = $AppMode
  $start.EnvironmentVariables['GSCODE_NSIS_STORE_LOG'] = Join-Path $fixture 'store-request.txt'
  if ($RealClients) {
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
  foreach ($mode in @('present','install','not-installed','cancel','store-failed')) {
    $target = Join-Path $fixture ('desktop-' + $mode)
    $storeLog = Join-Path $fixture 'store-request.txt'
    if (Test-Path -LiteralPath $storeLog) { [IO.File]::Delete($storeLog) }
    $selectedExe = if ($mode -eq 'cancel') { $cancelExe } else { $exe }
    $code = Run-Installer $selectedExe ('/S /D=' + $target) '' $mode
    $success = $mode -in @('present','install')
    Assert-Equal $code $(if ($success) { 0 } else { 1 })
    Assert-Equal (Test-Path -LiteralPath $storeLog) ($mode -ne 'present')
    if ($mode -ne 'present') { Assert-Equal ([IO.File]::ReadAllText($storeLog)) 'ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS' }
    $actions = [IO.File]::ReadAllLines((Join-Path $fixture 'actions.log'))
    Assert-Equal ($actions -contains 'Configure') $success
    Assert-Equal ($actions -contains 'DownloadCodex') $false
    if ($success) { Assert-Equal (Run-Installer (Join-Path $target 'Uninstall.exe') ('/S _?=' + $target)) 0 }
    Write-Host ('PASS native app-only installer: ' + $mode)
  }
  Write-Host ('Fixture: ' + $fixture)
  exit 0
}
$null = New-Item -ItemType Directory -Path (Join-Path $target 'workspaces/plan'), (Join-Path $target 'projects/sample')
[IO.File]::WriteAllText((Join-Path $target 'workspaces/plan/PLAN.md'), 'preserve-plan')
[IO.File]::WriteAllText((Join-Path $target 'projects/sample/main.ts'), 'preserve-code')
[IO.File]::WriteAllText((Join-Path $target 'user-note.txt'), 'preserve-note')
$argsText = '/S /D=' + $target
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
  foreach ($case in @(@('wsl-reboot', 3010), @('wsl-cancel', 1223), @('wsl-failure', 1), @('wsl-verify', 1), @('docker-engine', 1))) {
    Assert-Equal (Run-Installer $exe $argsText $case[0]) $case[1]
    Assert-Equal (Test-Path -LiteralPath (Join-Path $target 'windows/Open-Uri.ps1')) $false
    Assert-Equal (Test-Path -LiteralPath ('HKCU:\' + $protocol)) $false
    $actions = [IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))
    if ($actions -match '(?m)^(Configure|Record)\r?$') { throw 'Prerequisite failure must not change AI settings' }
  }
  Write-Host 'PASS WSL 재부팅·권한 취소·설치 실패·재검증 실패와 Docker 엔진 미준비에서 연결 설정 전 중단'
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
