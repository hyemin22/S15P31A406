param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-codex-setup-' + [Guid]::NewGuid().ToString('N'))
$bundleRoot = Join-Path $fixtureRoot 'bundle'
$fixtureConfig = Join-Path $fixtureRoot 'codex-config'
$null = New-Item -ItemType Directory -Path $bundleRoot -Force
$null = New-Item -ItemType Directory -Path $fixtureConfig -Force
Expand-Archive -LiteralPath $BundlePath -DestinationPath $bundleRoot
$childScript = Join-Path $fixtureRoot 'check.ps1'
$body = @'
param([string]$BundleRoot)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $BundleRoot 'windows/GSCode.Launcher.psm1') -Force
$null = Assert-GSCodeBundle $BundleRoot
[IO.File]::WriteAllText((Join-Path $env:CODEX_HOME 'config.toml'), '# preserve this comment' + [Environment]::NewLine + 'model_reasoning_effort = "low"' + [Environment]::NewLine)
$null = codex mcp add unrelated-keep --url https://unrelated.example.invalid/mcp
if ($LASTEXITCODE -ne 0) { throw 'Existing MCP fixture creation failed' }
$null = Initialize-GSCodeCodex $BundleRoot
$null = Initialize-GSCodeCodex $BundleRoot
$plugins = codex plugin list --json | Out-String | ConvertFrom-Json
if ($LASTEXITCODE -ne 0) { throw 'Plugin inspection failed' }
$expectedVersion = (Get-GSCodeConfig $BundleRoot).version
$installed = @($plugins.installed | Where-Object { $_.pluginId -eq 'gscode@gscode-start' -and $_.version -eq $expectedVersion })
if ($installed.Count -ne 1) { throw 'Plugin not installed exactly once' }
$markets = codex plugin marketplace list --json | Out-String | ConvertFrom-Json
if (@($markets.marketplaces | Where-Object { $_.name -eq 'gscode-start' }).Count -ne 1) { throw 'Marketplace not installed exactly once' }
$servers = @((codex mcp list --json | Out-String | ConvertFrom-Json))
if (@($servers | Where-Object { $_.name -eq 'gscode-start' -and $_.transport.url -eq 'https://deploy.test.gscode/mcp' }).Count -ne 1) { throw 'MCP registration mismatch' }
if (@($servers | Where-Object { $_.name -eq 'unrelated-keep' }).Count -ne 1) { throw 'Unrelated MCP configuration was changed' }
$settings = [IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'config.toml'))
if (-not $settings.Contains('# preserve this comment') -or -not $settings.Contains('model_reasoning_effort = "low"')) { throw 'Unrelated settings or comments were changed' }
if ($settings -notmatch '(?s)\[plugins\."gscode@gscode-start"\.mcp_servers\.gscode\]\s*enabled = false') { throw 'Desktop duplicate MCP policy missing' }
if ($settings -notmatch '(?s)\[plugins\."gscode@gscode"\]\s*enabled = false') { throw 'Old GSCode plugin still enabled' }
Write-Host 'PASS 실제 Codex CLI에서 플러그인 설치·MCP 등록·재설치 중복 방지·앱 설정 보존'
'@
[IO.File]::WriteAllText($childScript, $body, [Text.UTF8Encoding]::new($true))
$startInfo = New-Object Diagnostics.ProcessStartInfo
$startInfo.FileName = Join-Path $PSHOME 'powershell.exe'
$startInfo.Arguments = '-NoProfile -ExecutionPolicy Bypass -File "' + $childScript + '" -BundleRoot "' + $bundleRoot + '"'
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
# 자식 프로세스만 별도 Codex 설정을 쓴다. 실제 사용자 설정·인증·레지스트리는 바꾸지 않는다.
$startInfo.EnvironmentVariables['CODEX_HOME'] = $fixtureConfig
$process = [Diagnostics.Process]::Start($startInfo)
$outputTask = $process.StandardOutput.ReadToEndAsync()
$errorTask = $process.StandardError.ReadToEndAsync()
try {
  if (-not $process.WaitForExit(55000)) { $process.Kill(); throw 'Isolated Codex setup timed out' }
  [IO.File]::WriteAllText((Join-Path $fixtureRoot 'setup.stdout.log'), $outputTask.Result)
  [IO.File]::WriteAllText((Join-Path $fixtureRoot 'setup.stderr.log'), $errorTask.Result)
  if ($process.ExitCode -ne 0) { Write-Host $outputTask.Result; Write-Host $errorTask.Result; throw 'Isolated Codex setup failed' }
  Write-Host 'PASS actual Codex install, MCP registration, repeated setup, scoped policy'
  Write-Host ('1 Codex setup scenario passed; fixtures: ' + $fixtureRoot)
} finally { $process.Dispose() }
