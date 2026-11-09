param([string]$PayloadPath)
$ErrorActionPreference = 'Stop'
if (-not $PayloadPath) {
  $build = Get-Content -LiteralPath (Join-Path $PSScriptRoot '../build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  $PayloadPath = [string]$build.payload
}
$fixture = Join-Path $env:TEMP ('gscode-backup-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixture
function Assert-Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Run-BackupEntry([string]$Scope, [string]$Action) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Join-Path $PSHOME 'powershell.exe'
  $start.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $PayloadPath 'windows/Setup-Support.ps1') + '" -Action ' + $Action + ' -InstallRoot "' + (Join-Path $Scope 'GSCode') + '" -Clients claude -Transaction "' + (Join-Path $Scope 'backup') + '" -ResultPath "' + (Join-Path $Scope 'plan.ini') + '"'
  $start.UseShellExecute = $false; $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
  $start.EnvironmentVariables['CODEX_HOME'] = Join-Path $Scope 'codex'
  $start.EnvironmentVariables['CLAUDE_CONFIG_DIR'] = Join-Path $Scope 'claude'
  $start.EnvironmentVariables['CLAUDE_CODE_PLUGIN_CACHE_DIR'] = Join-Path $Scope 'claude/plugins'
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync(); $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(30000)) { $process.Kill(); throw 'Backup test timed out' }
    return @{ code = $process.ExitCode; output = $output.Result }
  } finally { $process.Dispose() }
}

$empty = Join-Path $fixture 'empty'
$null = New-Item -ItemType Directory -Path $empty
Assert-Equal (Run-BackupEntry $empty 'ConnectionPlan').code 0
Assert-Equal (Run-BackupEntry $empty 'BeginConnection').code 0
Write-Host 'PASS 새 PowerShell의 실제 설치 진입점에서 AI 설정이 없는 최초 백업 성공'

$locked = Join-Path $fixture 'locked'
$null = New-Item -ItemType Directory -Path (Join-Path $locked 'claude')
$lockedConfig = Join-Path $locked 'claude/.claude.json'
[IO.File]::WriteAllText($lockedConfig, '{"fixture":"private-fixture-only"}')
Assert-Equal (Run-BackupEntry $locked 'ConnectionPlan').code 0
$handle = [IO.File]::Open($lockedConfig, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
try {
  $failure = Run-BackupEntry $locked 'BeginConnection'
  Assert-Equal $failure.code 1
  Assert-Equal ($failure.output -match 'BACKUP-80070020') $true
  Assert-Equal ($failure.output.Contains('private-fixture-only') -or $failure.output.Contains($locked)) $false
} finally { $handle.Dispose() }
Write-Host 'PASS AI 설정 잠금은 백업 실패 진단 코드로 구분하고 파일 내용·경로는 비노출'

$invalid = Join-Path $fixture 'invalid'
$null = New-Item -ItemType Directory -Path (Join-Path $invalid 'claude')
Assert-Equal (Run-BackupEntry $invalid 'ConnectionPlan').code 0
[IO.File]::WriteAllText((Join-Path $invalid 'claude/.claude.json'), '{"private-fixture-only": invalid}')
$failure = Run-BackupEntry $invalid 'BeginConnection'
Assert-Equal $failure.code 1
Assert-Equal ($failure.output -match 'BACKUP-[0-9A-F]{8}') $true
Assert-Equal ($failure.output.Contains('private-fixture-only') -or $failure.output.Contains($invalid)) $false
Write-Host 'PASS 설치 중 생긴 잘못된 JSON의 오류 원문을 숨기고 진단 코드만 전달'
Write-Host ('Backup entrypoint scenarios passed; fixtures: ' + $fixture)
