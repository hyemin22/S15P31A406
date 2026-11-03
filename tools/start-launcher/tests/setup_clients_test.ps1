param([string]$PayloadPath)
$ErrorActionPreference = 'Stop'
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (-not $PayloadPath) {
  $build = Get-Content -LiteralPath (Join-Path $launcherRoot 'build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  $PayloadPath = [string]$build.payload
}
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-setup-clients-' + [Guid]::NewGuid().ToString('N'))
$root = Join-Path $fixture 'bundle with spaces'
$codexHome = Join-Path $fixture 'codex-home'
$claudeHome = Join-Path $fixture 'claude-home'
$null = New-Item -ItemType Directory -Path $fixture, $codexHome, $claudeHome
Copy-Item -LiteralPath $PayloadPath -Destination $root -Recurse
[IO.File]::WriteAllText((Join-Path $codexHome 'config.toml'), ('# preserve-fixture-comment' + [Environment]::NewLine + 'model_reasoning_effort = "low"' + [Environment]::NewLine))
[IO.File]::WriteAllText((Join-Path $claudeHome 'settings.json'), '{"env":{"GSCODE_FIXTURE_SETTING":"preserve"}}')

function Run-IsolatedScript([string]$Script, [string]$Arguments) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Join-Path $PSHOME 'powershell.exe'
  $start.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $Script + '" ' + $Arguments
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.EnvironmentVariables['CODEX_HOME'] = $codexHome
  $start.EnvironmentVariables['CLAUDE_CONFIG_DIR'] = $claudeHome
  $start.EnvironmentVariables['CLAUDE_CODE_PLUGIN_CACHE_DIR'] = Join-Path $claudeHome 'plugins'
  foreach ($name in @('CODEX_CA_CERTIFICATE', 'SSL_CERT_FILE', 'NODE_EXTRA_CA_CERTS', 'OPENAI_API_KEY', 'ANTHROPIC_API_KEY', 'CLAUDE_CODE_OAUTH_TOKEN')) { $start.EnvironmentVariables[$name] = '' }
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(180000)) { $process.Kill(); throw 'Isolated setup timed out' }
    # 외부 CLI 출력에는 인증 URL·환경 정보가 있을 수 있어 실패해도 출력하지 않는다.
    if ($process.ExitCode -ne 0) { throw ('Isolated setup failed, exit=' + $process.ExitCode + '; fixture=' + $fixture) }
  } finally { $process.Dispose() }
}

# NSIS와 똑같은 진입점을 각각 새 PowerShell 프로세스에서 호출한다.
# Launcher를 전역으로 먼저 import하면 모듈 의존성 누락을 놓치므로 import하지 않는다.
$support = Join-Path $root 'windows/Setup-Support.ps1'
foreach ($client in @('codex', 'claude', 'codex', 'claude')) {
  Run-IsolatedScript $support ('-Action Configure -InstallRoot "' + $root + '" -Client ' + $client)
  $record = Join-Path $root $(if ($client -eq 'codex') { 'ready.json' } else { 'ready-claude.json' })
  if (-not (Test-Path -LiteralPath $record)) { throw ('Missing readiness record: ' + $client) }
  Write-Host ('PASS fresh-process NSIS Configure: ' + $client)
}

$check = Join-Path $fixture 'verify.ps1'
$body = @'
param([string]$Root)
$ErrorActionPreference = 'Stop'
$config = Get-Content -LiteralPath (Join-Path $Root 'bundle.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$servers = @((codex mcp list --json | Out-String | ConvertFrom-Json))
if ($LASTEXITCODE -ne 0) { throw 'Codex list failed' }
$server = @($servers | Where-Object { $_.name -eq 'gscode-start' -and $_.transport.url -eq $config.mcpUrl })
if ($server.Count -ne 1) { throw 'Codex registration mismatch' }
$plugins = codex plugin list --json | Out-String | ConvertFrom-Json
if (@($plugins.installed | Where-Object { $_.pluginId -eq 'gscode@gscode-start' -and $_.version -eq $config.version }).Count -ne 1) { throw 'Codex plugin mismatch' }
$settings = [IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'config.toml'))
if (-not $settings.Contains('# preserve-fixture-comment') -or -not $settings.Contains('model_reasoning_effort = "low"')) { throw 'Codex settings lost' }
$markets = @(claude plugin marketplace list --json | Out-String | ConvertFrom-Json)
if ($LASTEXITCODE -ne 0 -or @($markets | Where-Object { $_.name -eq 'gscode-start-claude' }).Count -ne 1) { throw 'Claude marketplace mismatch' }
$server = claude mcp get gscode-start-claude | Out-String
if ($LASTEXITCODE -ne 0 -or -not $server.Contains($config.mcpUrl)) { throw 'Claude registration mismatch' }
$settings = Get-Content -LiteralPath (Join-Path $env:CLAUDE_CONFIG_DIR 'settings.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if ($settings.env.GSCODE_FIXTURE_SETTING -ne 'preserve') { throw 'Claude settings lost' }
'@
[IO.File]::WriteAllText($check, $body, [Text.UTF8Encoding]::new($true))
Run-IsolatedScript $check ('-Root "' + $root + '"')
Write-Host 'PASS actual Codex/Claude registration, repeated setup, and settings preservation'
Write-Host ('5 isolated setup scenarios passed; fixtures: ' + $fixture)
