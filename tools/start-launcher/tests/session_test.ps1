param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-session-test-' + [Guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $BundlePath) { Expand-Archive -LiteralPath $BundlePath -DestinationPath $fixtureRoot }
else {
  $payload = (Get-Content -LiteralPath (Join-Path $PSScriptRoot '../build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json).payload
  Copy-Item -LiteralPath $payload -Destination $fixtureRoot -Recurse
}
Import-Module (Join-Path $fixtureRoot 'windows/GSCode.Launcher.psm1') -Force
$workspace = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'workspaces/한글 공백')
$sessions = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'sessions')
$bin = Assert-GSCodeDirectory (Join-Path $fixtureRoot 'bin')
$record = Join-Path $fixtureRoot 'arguments.json'
Write-GSCodeJson (Join-Path $fixtureRoot 'ready.json') @{ version = (Get-GSCodeConfig $fixtureRoot).version; interface = 'desktop'; preparation = 'settings' }
$prompt = '기획만 저장해줘. 특수문자 & + " $()는 데이터야.'
$sessionPath = Join-Path $sessions 'test.json'
Write-GSCodeJson $sessionPath @{ root = $fixtureRoot; workspace = $workspace; prompt = $prompt }
$savedCodexHome=$env:CODEX_HOME
$savedClaudeHome=$env:CLAUDE_CONFIG_DIR
$savedClaudeCache=$env:CLAUDE_CODE_PLUGIN_CACHE_DIR
$env:CODEX_HOME=Assert-GSCodeDirectory (Join-Path $fixtureRoot 'codex-home')
$env:CLAUDE_CONFIG_DIR=Assert-GSCodeDirectory (Join-Path $fixtureRoot 'claude-home')
$env:CLAUDE_CODE_PLUGIN_CACHE_DIR=Join-Path $env:CLAUDE_CONFIG_DIR 'plugins'
# ChatGPT 앱에 포함된 엔진을 대신하는 격리 프로세스. 실제 연결 검사 경로(app-server·mcp list·mcp login)를 그대로 거친다.
$fakeEngineSource = @'
using System;
using System.IO;
using System.Text;
public class FakeAppEngine {
  static string Env(string name) { return Environment.GetEnvironmentVariable(name) ?? ""; }
  static string Inventory(string kind) {
    string all = "{\"list_projects\":{},\"get_project\":{},\"search_similar_projects\":{},\"list_data_sources\":{},\"list_templates\":{},\"get_rules\":{},\"get_rule\":{},\"check_project_name\":{},\"create_project\":{}}";
    string secret = " PRIVATE_FIXTURE_MUST_NOT_ESCAPE https://auth.example.test/oauth2/authorize?code=PRIVATE_FIXTURE_MUST_NOT_ESCAPE";
    string tools = kind == "ready" ? all : (kind == "missing" ? "{\"get_rules\":{}}" : "{}");
    string error = "null";
    if (kind == "expired") error = "\"failed to refresh OAuth tokens: OAuth authorization required" + secret + "\"";
    if (kind == "invalid") error = "\"MCP startup failed: OAuth token refresh failed: Server returned error response: invalid_client" + secret + "\"";
    if (kind == "cert") error = "\"OAuth metadata discovery failed: certificate verify failed: UnknownIssuer" + secret + "\"";
    if (kind == "network") error = "\"error sending request for url: dns error: failed to lookup address information" + secret + "\"";
    return "{\"id\":1,\"result\":{\"data\":[{\"name\":\"gscode-start\",\"authStatus\":\"oAuth\",\"tools\":" + tools + ",\"toolsError\":" + error + "}]}}";
  }
  public static void Main(string[] args) {
    Console.Error.WriteLine("PRIVATE_FIXTURE_MUST_NOT_ESCAPE");
    if (args.Length > 1 && args[0] == "mcp" && args[1] == "list") { Console.WriteLine("[{\"name\":\"gscode-start\",\"transport\":{\"url\":\"" + Env("GSCODE_TEST_MCP_URL") + "\"}}]"); return; }
    if (args.Length > 1 && args[0] == "mcp" && args[1] == "login") {
      File.AppendAllText(Env("GSCODE_TEST_LOGIN_RECORD"), "login\n");
      Console.WriteLine("PRIVATE_FIXTURE_MUST_NOT_ESCAPE");
      if (Env("GSCODE_TEST_LOGIN") == "cancel") Environment.Exit(7);
      return;
    }
    var input = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false), false);
    string line;
    while ((line = input.ReadLine()) != null) {
      if (line.Length == 0 || line[0] == '﻿') continue;
      if (line.Contains("\"initialize\"")) Console.WriteLine("{\"id\":0,\"result\":{}}");
      else if (line.Contains("mcpServerStatus/list")) {
        string record = Env("GSCODE_TEST_PROBE_RECORD");
        int index = File.Exists(record) ? File.ReadAllLines(record).Length : 0;
        File.AppendAllText(record, "probe\n");
        string[] kinds = Env("GSCODE_TEST_INVENTORY").Split(',');
        Console.WriteLine(Inventory(kinds[Math.Min(index, kinds.Length - 1)]));
      }
    }
  }
}
'@
$fakeEngine = Join-Path $bin 'app-engine.exe'
Add-Type -TypeDefinition $fakeEngineSource -OutputAssembly $fakeEngine -OutputType ConsoleApplication
$appModule=Join-Path $fixtureRoot 'windows/GSCode.Apps.psm1'
[IO.File]::AppendAllText($appModule, ("`nfunction Test-GSCodeDesktopApp { return `$true }; function Get-GSCodeChatGptEngine { if (`$env:GSCODE_TEST_NO_ENGINE) { throw 'engine missing' }; return '" + $fakeEngine.Replace("'", "''") + "' }; Export-ModuleMember -Function *-GSCode*"), [Text.UTF8Encoding]::new($true))
# 실패 안내창은 테스트에서 띄우지 않고 파일로 기록한다.
$runCodex = Join-Path $fixtureRoot 'windows/Run-Codex.ps1'
$runSource = [IO.File]::ReadAllText($runCodex)
$noticeCall = '$null = [System.Windows.MessageBox]::Show($message, ''GSCode 시작 안내'')'
if (-not $runSource.Contains($noticeCall)) { throw 'Run-Codex notice call changed' }
[IO.File]::WriteAllText($runCodex, $runSource.Replace($noticeCall, '[IO.File]::WriteAllText($env:GSCODE_TEST_NOTICE, $message)'), [Text.UTF8Encoding]::new($true))
$probeRecord = Join-Path $fixtureRoot 'probes.txt'
$loginRecord = Join-Path $fixtureRoot 'logins.txt'
$noticeRecord = Join-Path $fixtureRoot 'notice.txt'
$mcpUrl = (Get-GSCodeConfig $fixtureRoot).mcpUrl
$env:GSCODE_TEST_INVENTORY = 'ready'
$env:GSCODE_TEST_MCP_URL = $mcpUrl
$env:GSCODE_TEST_PROBE_RECORD = $probeRecord
$env:GSCODE_TEST_LOGIN_RECORD = $loginRecord
$env:GSCODE_TEST_NOTICE = $noticeRecord
$desktopModule = Join-Path $fixtureRoot 'windows/GSCode.Desktop.psm1'
$desktopSource = [IO.File]::ReadAllText($desktopModule)
$desktopSource += [Environment]::NewLine + @'
Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public static class GSCodeConsoleProbe { [DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow(); }'
function Start-Process {
  param($FilePath, $ErrorAction)
  if ([GSCodeConsoleProbe]::GetConsoleWindow() -ne [IntPtr]::Zero) { throw 'Worker created an unwanted console window' }
  [IO.File]::WriteAllText($env:GSCODE_TEST_ARGUMENTS, $FilePath)
  [IO.File]::AppendAllText($env:GSCODE_TEST_ARGUMENTS + '.opens', "open`n")
}
Export-ModuleMember -Function *-GSCode*
'@
[IO.File]::WriteAllText($desktopModule, $desktopSource, [Text.UTF8Encoding]::new($true))
$prerequisitesModule = Join-Path $fixtureRoot 'windows/GSCode.Prerequisites.psm1'
[IO.File]::AppendAllText($prerequisitesModule, [Environment]::NewLine + 'function Test-GSCodeDesktopInstalled { return $true }; function Update-GSCodeToolPath { }; Export-ModuleMember -Function *-GSCode*')
$startInfo = New-Object Diagnostics.ProcessStartInfo
$startInfo.FileName = Join-Path $PSHOME 'powershell.exe'
$startInfo.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $fixtureRoot 'windows/Run-Codex.ps1') + '" -SessionFile "' + $sessionPath + '"'
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
$startInfo.EnvironmentVariables['PATH'] = (Join-Path $env:WINDIR 'System32')
$startInfo.EnvironmentVariables['GSCODE_TEST_ARGUMENTS'] = $record
$startInfo.EnvironmentVariables['GSCODE_TEST_POLICY'] = Join-Path $fixtureRoot 'policy.txt'
foreach ($name in @('GSCODE_TEST_INVENTORY', 'GSCODE_TEST_MCP_URL', 'GSCODE_TEST_PROBE_RECORD', 'GSCODE_TEST_LOGIN_RECORD', 'GSCODE_TEST_NOTICE')) { $startInfo.EnvironmentVariables[$name] = [Environment]::GetEnvironmentVariable($name) }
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
  Write-Host 'PASS 실제 Run-Codex 진입점: ChatGPT 앱 URL·폴더·한글/특수문자·도우미 경로 (앱 설치 탐지·OS 앱 실행 대체)'
  Write-Host ('1 session entrypoint scenario passed; fixtures: ' + $fixtureRoot)
} finally { $process.Dispose() }

# 실제 Run-Codex가 연결 검사에 성공했을 때만 기획 대화를 한 번 열고, 실패하면 원인별 분류와 단계를 남기는지 확인한다.
function Lines([string]$Path) { if (Test-Path -LiteralPath $Path) { return @(Get-Content -LiteralPath $Path).Count }; return 0 }
function Invoke-RunCodexScenario([string]$Inventory, [string]$Login = 'success', [string]$McpUrl = $mcpUrl, [switch]$NoEngine) {
  foreach ($path in @($probeRecord, $loginRecord, $noticeRecord, ($record + '.opens'))) { if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force } }
  $startInfo.EnvironmentVariables['GSCODE_TEST_INVENTORY'] = $Inventory
  $startInfo.EnvironmentVariables['GSCODE_TEST_LOGIN'] = $Login
  $startInfo.EnvironmentVariables['GSCODE_TEST_MCP_URL'] = $McpUrl
  $startInfo.EnvironmentVariables['GSCODE_TEST_NO_ENGINE'] = $(if ($NoEngine) { '1' } else { '' })
  $process = [Diagnostics.Process]::Start($startInfo)
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(30000)) { $process.Kill(); throw ('Connection scenario timed out: ' + $Inventory) }
    $statusText = [IO.File]::ReadAllText([IO.Path]::ChangeExtension($sessionPath, 'status.json'))
    $notice = if (Test-Path -LiteralPath $noticeRecord) { [IO.File]::ReadAllText($noticeRecord) } else { '' }
    foreach ($text in @($statusText, $notice, $outputTask.Result, $errorTask.Result)) {
      if ($text.Contains('PRIVATE_FIXTURE_MUST_NOT_ESCAPE') -or $text.Contains('auth.example.test')) { throw ('Private connection output escaped: ' + $Inventory) }
    }
    return [pscustomobject]@{ ExitCode = $process.ExitCode; Status = ($statusText | ConvertFrom-Json); Notice = $notice; Opens = (Lines ($record + '.opens')); Logins = (Lines $loginRecord); Probes = (Lines $probeRecord) }
  } finally { $process.Dispose() }
}
function Expect-Opened($Run, [int]$Logins, [int]$Probes, [string]$Name) {
  if ($Run.ExitCode -ne 0 -or $Run.Status.state -ne 'requested' -or $Run.Opens -ne 1 -or $Run.Logins -ne $Logins -or $Run.Probes -ne $Probes) { throw ($Name + ': ' + ($Run | ConvertTo-Json -Depth 5 -Compress)) }
  Write-Host ('PASS 실제 Run-Codex 연결 검사 성공 후 대화 1회 열기: ' + $Name)
}
function Expect-Blocked($Run, [string]$Failure, [string]$Phase, [int]$Logins, [string]$Guidance, [string]$Name) {
  if ($Run.ExitCode -eq 0 -or $Run.Status.state -ne 'failed' -or $Run.Opens -ne 0 -or $Run.Logins -ne $Logins) { throw ($Name + ': ' + ($Run | ConvertTo-Json -Depth 5 -Compress)) }
  if ($Run.Status.failure -ne $Failure -or $Run.Status.phase -ne $Phase) { throw ($Name + ' classification: ' + ($Run.Status | ConvertTo-Json -Compress)) }
  if (-not $Run.Notice.Contains('Codex 대화를 열지 않았어요') -or -not $Run.Notice.Contains($Guidance) -or $Run.Status.message -ne $Run.Notice) { throw ($Name + ' guidance: ' + $Run.Notice) }
  Write-Host ('PASS 실제 Run-Codex 연결 실패 시 대화 미실행·원인 안내: ' + $Name)
}
Expect-Opened (Invoke-RunCodexScenario 'ready') 0 1 '정상 연결'
Expect-Opened (Invoke-RunCodexScenario 'expired,ready') 1 2 '로그인 필요 → 로그인 → 재검사'
Expect-Opened (Invoke-RunCodexScenario 'invalid,ready') 1 2 'invalid_client → 로그인으로 다시 등록 → 재검사'
Expect-Blocked (Invoke-RunCodexScenario 'expired' 'cancel') 'login-cancelled' 'connection' 1 '동의를 완료' '로그인 취소'
Expect-Blocked (Invoke-RunCodexScenario 'invalid,invalid') 'client-rejected' 'connection' 1 '로그인 앱 등록' 'invalid_client 지속'
Expect-Blocked (Invoke-RunCodexScenario 'expired,expired') 'auth' 'connection' 1 '반복해서 열지 않았어요' '로그인 후에도 인증 실패'
Expect-Blocked (Invoke-RunCodexScenario 'cert') 'certificate' 'connection' 0 '인증서' '인증서 오류'
Expect-Blocked (Invoke-RunCodexScenario 'network') 'network' 'connection' 0 '네트워크' '네트워크 오류'
Expect-Blocked (Invoke-RunCodexScenario 'missing') 'missing-tools' 'connection' 0 'create_project' '필수 도구 누락'
Expect-Blocked (Invoke-RunCodexScenario 'ready' -McpUrl 'https://other.example.test/mcp') 'config' 'config' 0 '서버 주소' '연결 설정의 서버 불일치'
Expect-Blocked (Invoke-RunCodexScenario 'ready' -NoEngine) 'engine-missing' 'engine' 0 'ChatGPT 앱' '앱 엔진 없음'
$startInfo.EnvironmentVariables['GSCODE_TEST_INVENTORY'] = 'ready'
$startInfo.EnvironmentVariables['GSCODE_TEST_MCP_URL'] = $mcpUrl
$startInfo.EnvironmentVariables['GSCODE_TEST_NO_ENGINE'] = ''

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
    if ($ready.preparation -ne 'settings' -or -not (Test-Path -LiteralPath (Join-Path $env:CODEX_HOME 'config.toml'))) { throw ('Actual app settings preparation was skipped: ' + $setupState) }
    $received = [Uri][IO.File]::ReadAllText($record)
    if ($received.Scheme -ne 'codex' -or -not ([Uri]::UnescapeDataString($received.Query)).Contains($prompt)) { throw ('Initialized session lost the desktop request: ' + $setupState) }
    Write-Host ('PASS 실제 초기화 뒤 첫 실행: ' + $setupState + ' (독립 CLI 없음·앱 설치 탐지와 OS 앱 실행만 대체)')
  } finally { $process.Dispose() }
}

# 실제 Start-GSCodeSession으로 콘솔 없이 실행하고, 종료 후 같은 요청을 반복한다.
$previousPath = $env:PATH
$previousRecord = $env:GSCODE_TEST_ARGUMENTS
try {
  $env:PATH = (Join-Path $env:WINDIR 'System32')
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
      catch [System.IO.IOException] { }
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
  $env:CODEX_HOME=$savedCodexHome
  $env:CLAUDE_CONFIG_DIR=$savedClaudeHome
  $env:CLAUDE_CODE_PLUGIN_CACHE_DIR=$savedClaudeCache
  $env:GSCODE_TEST_ARGUMENTS = $previousRecord
}
