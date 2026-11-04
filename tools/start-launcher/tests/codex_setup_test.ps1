param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-codex-setup-' + [Guid]::NewGuid().ToString('N'))
$bundleRoot = Join-Path $fixtureRoot 'bundle'
$fixtureConfig = Join-Path $fixtureRoot 'codex-config'
$null = New-Item -ItemType Directory -Path $fixtureConfig -Force
if (Test-Path -LiteralPath $BundlePath) { Expand-Archive -LiteralPath $BundlePath -DestinationPath $bundleRoot }
else {
  $payload=(Get-Content -LiteralPath (Join-Path $PSScriptRoot '../build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json).payload
  Copy-Item -LiteralPath $payload -Destination $bundleRoot -Recurse -Force
}
$appModule=Join-Path $bundleRoot 'windows/GSCode.Apps.psm1'
[IO.File]::AppendAllText($appModule,"`nfunction Test-GSCodeDesktopApp { return `$true }; function Get-GSCodeChatGptEngine { throw 'No independent CLI required' }; Export-ModuleMember -Function *-GSCode*",[Text.UTF8Encoding]::new($true))
$configPath=Join-Path $bundleRoot 'bundle.json'
$config=Get-Content -LiteralPath $configPath -Raw -Encoding UTF8 | ConvertFrom-Json
$config.files.'windows/GSCode.Apps.psm1'=(Get-FileHash -LiteralPath $appModule -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($configPath,($config | ConvertTo-Json -Depth 30),[Text.UTF8Encoding]::new($false))
$childScript = Join-Path $fixtureRoot 'check.ps1'
$body = @'
param([string]$BundleRoot)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $BundleRoot 'windows/GSCode.Launcher.psm1') -Force
$null = Assert-GSCodeBundle $BundleRoot
[IO.File]::WriteAllText((Join-Path $env:CODEX_HOME 'config.toml'), '# preserve this comment' + [Environment]::NewLine + 'model_reasoning_effort = "low"' + [Environment]::NewLine)
[IO.File]::AppendAllText((Join-Path $env:CODEX_HOME 'config.toml'), "`n[mcp_servers.unrelated-keep]`nurl = 'https://unrelated.example.invalid/mcp'`n")
$null = Initialize-GSCodeCodex $BundleRoot
$first = [IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'config.toml'))
$null = Initialize-GSCodeCodex $BundleRoot
$second = [IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'config.toml'))
if ($first -cne $second) { throw 'Repeated app preparation changed settings' }
$expectedUrl=(Get-GSCodeConfig $BundleRoot).mcpUrl
if (-not $second.Contains($expectedUrl) -or -not $second.Contains('[marketplaces.gscode-start]') -or -not $second.Contains('[mcp_servers.unrelated-keep]')) { throw 'App declarations or unrelated MCP mismatch' }
$ready=Get-Content -LiteralPath (Join-Path $BundleRoot 'ready.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if ($ready.preparation -ne 'settings' -or $ready.authentication -ne 'app') { throw 'Settings preparation was confused with authentication' }
$settings = [IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'config.toml'))
if (-not $settings.Contains('# preserve this comment') -or -not $settings.Contains('model_reasoning_effort = "low"')) { throw 'Unrelated settings or comments were changed' }
if ($settings -notmatch '(?s)\[plugins\."gscode@gscode-start"\.mcp_servers\.gscode\]\s*enabled = false') { throw 'Desktop duplicate MCP policy missing' }
if ($settings -notmatch '(?s)\[plugins\."gscode@gscode"\]\s*enabled = false') { throw 'Old GSCode plugin still enabled' }
Write-Host 'PASS CLI 없는 ChatGPT 앱 설정 준비·MCP 선언·재설치 중복 방지·다른 설정 보존'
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
  Write-Host 'PASS ChatGPT app settings, MCP declarations, repeated setup, scoped policy'
  Write-Host ('1 Codex setup scenario passed; fixtures: ' + $fixtureRoot)
} finally { $process.Dispose() }
