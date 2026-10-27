param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-session-test-' + [Guid]::NewGuid().ToString('N'))
Expand-Archive -LiteralPath $BundlePath -DestinationPath $fixtureRoot
Import-Module (Join-Path $fixtureRoot 'windows/GSCode.Launcher.psm1') -Force
$workspace = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'workspaces/한글 공백')
$sessions = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'sessions')
$bin = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'bin')
$record = Join-Path $fixtureRoot 'arguments.json'
Write-GSCodeJson (Join-Path $fixtureRoot 'ready.json') @{ version = (Get-GSCodeConfig $fixtureRoot).version; interface = 'desktop' }
$prompt = '기획만 저장해줘. 특수문자 & + " $()는 데이터야.'
$sessionPath = Join-Path $sessions 'test.json'
Write-GSCodeJson $sessionPath @{ root = $fixtureRoot; workspace = $workspace; prompt = $prompt }
$fakeCodex = @'
$CliArgs = @($args)
$global:LASTEXITCODE = 0
if (($CliArgs -join ' ') -eq 'plugin add --help') { Write-Output 'Install plugin from marketplace'; return }
if (($CliArgs -join ' ') -eq 'plugin marketplace list --json') { Write-Output '{"marketplaces":[]}'; return }
if ($CliArgs.Count -eq 4 -and ($CliArgs[0..2] -join ' ') -eq 'plugin marketplace add') { return }
if (($CliArgs -join ' ') -eq 'plugin add gscode@gscode-start') { return }
if (($CliArgs -join ' ') -eq 'mcp list --json') { Write-Output '[{"name":"gscode-start","transport":{"url":"https://deploy.test.gscode/mcp"},"auth_status":"o_auth"}]'; return }
throw ('Unexpected interactive CLI call: ' + ($CliArgs -join ' '))
'@
[IO.File]::WriteAllText((Join-Path $bin 'codex.ps1'), $fakeCodex, [Text.UTF8Encoding]::new($true))
# OAuth 네트워크 경계와 OS 앱 실행을 대체하고, 실제 준비 순서와 URL 생성은 실행한다.
$connectionModule = Join-Path $fixtureRoot 'windows/GSCode.Connection.psm1'
[IO.File]::AppendAllText($connectionModule, [Environment]::NewLine + @'
function Get-GSCodeMcpInventory([string]$CodexPath) {
  $tools = [ordered]@{}
  foreach ($name in @('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')) { $tools[$name] = @{} }
  return [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]$tools; toolsError = $null }
}
Export-ModuleMember -Function *-GSCode*
'@)
$desktopModule = Join-Path $fixtureRoot 'windows/GSCode.Desktop.psm1'
$desktopSource = [IO.File]::ReadAllText($desktopModule)
$desktopSource += [Environment]::NewLine + @'
Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public static class GSCodeConsoleProbe { [DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow(); }'
function Start-Process {
  param($FilePath, $ErrorAction)
  if ([GSCodeConsoleProbe]::GetConsoleWindow() -ne [IntPtr]::Zero) { throw 'Worker created an unwanted console window' }
  [IO.File]::WriteAllText($env:GSCODE_TEST_ARGUMENTS, $FilePath)
}
function Set-GSCodeDesktopPolicy([string]$CodexPath) {
  [IO.File]::WriteAllText($env:GSCODE_TEST_POLICY, 'applied')
}
Export-ModuleMember -Function *-GSCode*
'@
[IO.File]::WriteAllText($desktopModule, $desktopSource, [Text.UTF8Encoding]::new($true))
$prerequisitesModule = Join-Path $fixtureRoot 'windows/GSCode.Prerequisites.psm1'
[IO.File]::AppendAllText($prerequisitesModule, [Environment]::NewLine + 'function Test-GSCodeDesktopInstalled { return $true }; Export-ModuleMember -Function *-GSCode*')
$startInfo = New-Object Diagnostics.ProcessStartInfo
$startInfo.FileName = Join-Path $PSHOME 'powershell.exe'
$startInfo.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $fixtureRoot 'windows/Run-Codex.ps1') + '" -SessionFile "' + $sessionPath + '"'
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
$startInfo.EnvironmentVariables['PATH'] = $bin + ';' + $env:PATH
$startInfo.EnvironmentVariables['GSCODE_TEST_ARGUMENTS'] = $record
$startInfo.EnvironmentVariables['GSCODE_TEST_POLICY'] = Join-Path $fixtureRoot 'policy.txt'
$process = [Diagnostics.Process]::Start($startInfo)
$outputTask = $process.StandardOutput.ReadToEndAsync()
$errorTask = $process.StandardError.ReadToEndAsync()
try {
  if (-not $process.WaitForExit(15000)) { $process.Kill(); throw 'Session entrypoint timed out' }
  if ($process.ExitCode -ne 0) { throw ($outputTask.Result + $errorTask.Result) }
  $received = [Uri][IO.File]::ReadAllText($record)
  if ($received.Scheme -ne 'codex' -or $received.Host -ne 'new') { throw 'Desktop deep link missing' }
  $fields = @{}
  foreach ($part in $received.Query.TrimStart('?').Split('&')) { $pair = $part -split '=', 2; $fields[$pair[0]] = [Uri]::UnescapeDataString($pair[1]) }
  if ($fields.path -ne $workspace) { throw 'Desktop workspace changed' }
  if (-not $fields.prompt.Contains($prompt) -or -not $fields.prompt.StartsWith('[@GSCode](plugin://gscode@gscode-start)')) { throw 'Desktop plugin mention or prompt changed' }
  $context = $fields.prompt.Split([string[]]@('시작 도우미 정보(JSON): '), [StringSplitOptions]::None)[-1] | ConvertFrom-Json
  if ($context.root -ne $fixtureRoot) { throw 'Launcher root missing for already-running app' }
  Write-Host 'PASS 실제 Run-Codex 진입점: 연결 검사·Codex 앱 URL·폴더·한글/특수문자·도우미 경로 (OAuth 전송·OS 앱 실행 대체)'
  Write-Host ('1 session entrypoint scenario passed; fixtures: ' + $fixtureRoot)
} finally { $process.Dispose() }

# 처음 설치하거나 버전이 바뀌면 실제 Initialize-GSCodeCodex를 거친 뒤에도 앱 실행까지 이어져야 한다.
foreach ($setupState in @('missing', 'outdated')) {
  $readyPath = Join-Path $fixtureRoot 'ready.json'
  if ($setupState -eq 'missing') { Remove-Item -LiteralPath $readyPath -Force }
  else { Write-GSCodeJson $readyPath @{ version = '0.0.0'; interface = 'desktop' } }
  Remove-Item -LiteralPath $record -Force
  $policyRecord = Join-Path $fixtureRoot 'policy.txt'
  if (Test-Path -LiteralPath $policyRecord) { Remove-Item -LiteralPath $policyRecord -Force }
  $process = [Diagnostics.Process]::Start($startInfo)
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(15000)) { $process.Kill(); throw ('Setup session timed out: ' + $setupState) }
    if ($process.ExitCode -ne 0) { throw ($outputTask.Result + $errorTask.Result) }
    $status = Get-Content -LiteralPath ([IO.Path]::ChangeExtension($sessionPath, 'status.json')) -Raw -Encoding UTF8 | ConvertFrom-Json
    $ready = Get-Content -LiteralPath $readyPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($status.state -ne 'requested' -or $ready.version -ne (Get-GSCodeConfig $fixtureRoot).version) { throw ('Initialization did not finish: ' + $setupState) }
    if (-not (Test-Path -LiteralPath $policyRecord)) { throw ('Actual initialization was skipped: ' + $setupState) }
    $received = [Uri][IO.File]::ReadAllText($record)
    if ($received.Scheme -ne 'codex' -or -not ([Uri]::UnescapeDataString($received.Query)).Contains($prompt)) { throw ('Initialized session lost the desktop request: ' + $setupState) }
    Write-Host ('PASS 실제 초기화 뒤 첫 실행: ' + $setupState + ' (외부 CLI·설정 API·OAuth·OS 앱 실행 대체)')
  } finally { $process.Dispose() }
}

# 실제 Start-GSCodeSession으로 콘솔 없이 실행하고, 종료 후 같은 요청을 반복한다.
$previousPath = $env:PATH
$previousRecord = $env:GSCODE_TEST_ARGUMENTS
try {
  $env:PATH = $bin + ';' + $env:PATH
  $env:GSCODE_TEST_ARGUMENTS = $record
  $repeatSession = [pscustomobject]@{ workspace = $workspace; prompt = $prompt }
  foreach ($attempt in 1..3) {
    $statusFile = Join-Path $sessions 'repeat.status.json'
    if (Test-Path -LiteralPath $statusFile) { Remove-Item -LiteralPath $statusFile -Force }
    if (-not (Start-GSCodeSession $fixtureRoot $repeatSession 'repeat')) { throw 'Closed session was incorrectly blocked on retry' }
    $marker = Get-Content -LiteralPath (Join-Path $sessions 'repeat.process.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while ($timer.Elapsed.TotalSeconds -lt 15) {
      # Windows에서 상태 파일을 교체하는 순간의 파일 부재는 다음 조회에서 다시 확인한다.
      $status = $null
      try { $status = Get-Content -LiteralPath $statusFile -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json }
      catch [System.Management.Automation.ItemNotFoundException] { }
      $worker = Get-Process -Id $marker.processId -ErrorAction SilentlyContinue
      if ($status -and $status.state -eq 'failed') { throw $status.message }
      if ($status -and $status.state -eq 'requested' -and -not $worker) { break }
      Start-Sleep -Milliseconds 100
    }
    if (-not $status -or $status.state -ne 'requested' -or $worker) { throw 'Console-free session launch did not finish' }
    $received = [Uri][IO.File]::ReadAllText($record)
    if ($received.Scheme -ne 'codex' -or -not ([Uri]::UnescapeDataString($received.Query)).Contains($prompt)) { throw 'Retry lost the desktop request' }
    Write-Host ('PASS 실제 콘솔 없는 작업 프로세스 실행·종료 후 동일 요청 재실행 ' + $attempt + '/3')
  }
} finally {
  $env:PATH = $previousPath
  $env:GSCODE_TEST_ARGUMENTS = $previousRecord
}
