$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Connection.psm1') -Force
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-connection-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $testRoot
$connection = Get-Module GSCode.Connection
$passed = 0
function Check([string]$Name, [scriptblock]$Test) {
  try { & $Test; $script:passed++; Write-Host "PASS $Name" } catch { throw "$Name : $($_.Exception.Message)" }
}
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action } catch { $failed = $true }; if (-not $failed) { throw 'Expected rejection' } }

# 실제 JSON-RPC 자식 프로세스로 handshake, 알림 무시, CA 상속, 타임아웃과 출력 차단을 검증한다.
$fakeSource = @'
using System;
using System.Threading;
public class FakeCodex {
  public static void Main(string[] args) {
    if (Environment.GetEnvironmentVariable("CODEX_CA_CERTIFICATE") != Environment.GetEnvironmentVariable("GSCODE_TEST_CA")) Environment.Exit(8);
    Console.Error.WriteLine("PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE");
    if (args.Length > 0 && args[0] == "mcp") {
      string loginMode = Environment.GetEnvironmentVariable("GSCODE_TEST_MODE");
      Console.WriteLine("PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE");
      if (loginMode == "login-timeout") Thread.Sleep(3000);
      if (loginMode == "login-cancel") Environment.Exit(7);
      return;
    }
    // BOM을 자동으로 지우지 않는 실제 app-server처럼 첫 요청 앞의 BOM을 오류로 본다.
    var input = new System.IO.StreamReader(Console.OpenStandardInput(), new System.Text.UTF8Encoding(false), false);
    string line;
    while ((line = input.ReadLine()) != null) {
      if (line.Length == 0) continue;
      if (line[0] == '﻿') { Console.Error.WriteLine("Failed to deserialize JSONRPCMessage"); continue; }
      if (line.Contains("initialize\"")) { Console.WriteLine("{\"id\":0,\"result\":{}}"); }
      else if (line.Contains("mcpServerStatus/list")) {
        string mode = Environment.GetEnvironmentVariable("GSCODE_TEST_MODE");
        if (mode == "timeout") { Thread.Sleep(3000); return; }
        if (mode == "exit") return;
        if (mode == "malformed") { Console.WriteLine("PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE"); return; }
        Console.WriteLine("{\"method\":\"notification\",\"params\":{}}");
        if (mode == "rpc-auth-error") { Console.WriteLine("{\"id\":1,\"error\":{\"message\":\"invalid_client PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE\"}}"); continue; }
        if (mode == "rpc-error") { Console.WriteLine("{\"id\":1,\"error\":{\"message\":\"PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE\"}}"); continue; }
        Console.WriteLine("{\"id\":1,\"result\":{\"data\":[{\"name\":\"gscode-start\",\"authStatus\":\"oAuth\",\"tools\":{\"get_rules\":{}},\"toolsError\":null}]}}");
      }
    }
  }
}
'@
$fakeExe = Join-Path $testRoot 'codex.exe'
Add-Type -TypeDefinition $fakeSource -OutputAssembly $fakeExe -OutputType ConsoleApplication
$oldCa = $env:CODEX_CA_CERTIFICATE
try {
  $env:GSCODE_TEST_CA = Join-Path $testRoot 'public-ca.pem'
  $env:CODEX_CA_CERTIFICATE = $env:GSCODE_TEST_CA
  $env:GSCODE_TEST_MODE = 'ready'
  Check '실제 JSON-RPC handshake·알림 처리·로컬 공개 CA 환경 상속' {
    $inventory = Get-GSCodeMcpInventory $fakeExe
    Equal $inventory.name 'gscode-start'
    Equal $inventory.tools.PSObject.Properties.Name 'get_rules'
  }
  Check 'UTF-8(BOM) 콘솔 입력 인코딩에서도 첫 요청 앞에 BOM을 보내지 않음' {
    $previousInput = [Console]::InputEncoding
    try {
      [Console]::InputEncoding = [Text.UTF8Encoding]::new($true)
      $env:GSCODE_TEST_MODE = 'ready'
      Equal (Get-GSCodeMcpInventory $fakeExe 5000).name 'gscode-start'
      Equal ([Console]::InputEncoding.GetPreamble().Length) 3
    } finally { [Console]::InputEncoding = $previousInput }
  }
  $expectedFailures = @{ 'rpc-error' = 'protocol'; 'rpc-auth-error' = 'client-rejected'; 'exit' = 'protocol'; 'timeout' = 'timeout'; 'malformed' = 'protocol' }
  foreach ($mode in @('rpc-error', 'rpc-auth-error', 'exit', 'timeout', 'malformed')) {
    $env:GSCODE_TEST_MODE = $mode
    Check ('연결 ' + $mode + ' 실패를 ' + $expectedFailures[$mode] + '로 분류하고 비밀 stdout/stderr를 노출하지 않음') {
      $message = ''
      $code = $null
      try { Get-GSCodeMcpInventory $fakeExe 250 | Out-Null } catch { $message = $_.Exception.Message; $code = Get-GSCodeConnectionErrorCode $_ }
      if (-not $message -or $message.Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE')) { throw 'Failure was hidden or private output escaped' }
      Equal $code $expectedFailures[$mode]
    }
  }
  Check '실제 로그인 자식 프로세스 성공 시 stdout·stderr를 반환하지 않음' {
    $env:GSCODE_TEST_MODE = 'login-success'
    Equal (@(Invoke-GSCodeMcpLogin $fakeExe).Count) 0
  }
  foreach ($mode in @('login-cancel', 'login-timeout')) {
    $env:GSCODE_TEST_MODE = $mode
    Check ('실제 ' + $mode + '는 실패하고 인증 출력을 노출하지 않음') {
      $message = ''
      $code = $null
      try { Invoke-GSCodeMcpLogin $fakeExe 250 } catch { $message = $_.Exception.Message; $code = Get-GSCodeConnectionErrorCode $_ }
      if (-not $message -or $message.Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE')) { throw 'Login failure hidden or private output escaped' }
      Equal $code $(if ($mode -eq 'login-cancel') { 'login-cancelled' } else { 'login-timeout' })
    }
  }
} finally {
  $env:CODEX_CA_CERTIFICATE = $oldCa
  Remove-Item Env:GSCODE_TEST_CA, Env:GSCODE_TEST_MODE -ErrorAction SilentlyContinue
}

# 저장된 auth_status 대신 실제 탐색 결과로 판정하는 상태 전이를 확인한다.
& $connection {
  function script:Get-GSCodeMcpInventory([string]$CodexPath) {
    $index = [Math]::Min($script:probeCalls, $script:inventories.Count - 1)
    $script:probeCalls++
    return $script:inventories[$index]
  }
  function script:Invoke-GSCodeMcpLogin([string]$CodexPath) {
    $script:loginCalls++
    if ($script:cancelLogin) { throw (New-GSCodeConnectionError 'login-cancelled') }
  }
}
$toolMap = [ordered]@{}
foreach ($name in @('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')) { $toolMap[$name] = @{} }
function Server([string]$ToolsError, [string]$AuthStatus = 'oAuth', $Tools = [pscustomobject]@{}) {
  [pscustomobject]@{ name = 'gscode-start'; authStatus = $AuthStatus; tools = $Tools; toolsError = $(if ($ToolsError) { $ToolsError } else { $null }) }
}
# 오류 원문에 섞일 수 있는 비밀값·인증 URL 대용. 안내·상태 파일에 남으면 실패한다.
$secret = ' PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE https://auth.example.test/oauth2/authorize?code=PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE'
$ready = Server '' 'oAuth' ([pscustomobject]$toolMap)
$expired = Server ('failed to refresh OAuth tokens: OAuth authorization required' + $secret)
$invalidClient = Server ('MCP startup failed: OAuth token refresh failed: Server returned error response: invalid_client' + $secret)
$certificate = Server ('OAuth metadata discovery failed: certificate verify failed: UnknownIssuer' + $secret)
$network = Server ('error sending request for url: dns error: failed to lookup address information' + $secret)
$timeout = Server ('MCP startup failed: request timed out' + $secret)
$notLoggedInOffline = Server ('error sending request: connection refused' + $secret) 'notLoggedIn'
$notLoggedIn = Server '' 'notLoggedIn'
$missing = Server '' 'oAuth' ([pscustomobject]@{ get_rules = @{} })
$serverError = Server ('MCP startup failed: handshake returned 500' + $secret)
function Configure($Inventories, [bool]$Cancel = $false) {
  & $connection { param($Values, $Cancel) $script:inventories = @($Values); $script:probeCalls = 0; $script:loginCalls = 0; $script:cancelLogin = $Cancel } $Inventories $Cancel
}
function Calls([string]$Name) { & $connection { param($Name) Get-Variable -Scope Script -Name $Name -ValueOnly } $Name }
$statusFile = Join-Path $testRoot 'connection.status.json'
function Failure([scriptblock]$Action) {
  $code = $null; $message = ''
  try { & $Action } catch { $code = Get-GSCodeConnectionErrorCode $_; $message = $_.Exception.Message }
  if (-not $code) { throw 'Expected classified rejection' }
  if ($message.Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE') -or $message.Contains('https://')) { throw 'Private error text escaped' }
  if ([IO.File]::ReadAllText($statusFile).Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE')) { throw 'Private error text escaped to status' }
  return [pscustomobject]@{ Code = $code; Message = $message }
}
Check '기획 도구가 실제로 모두 있으면 재로그인하지 않음' {
  Configure @($ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (Calls loginCalls) 0
  Equal (Calls probeCalls) 1
}
Check '등록은 oAuth여도 만료됐으면 로그인 1회 뒤 새 연결로 재검사' {
  Configure @($expired, $ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (Calls loginCalls) 1
  Equal (Calls probeCalls) 2
}
Check '로그인한 적 없는 연결은 로그인 1회 뒤 재검사' {
  Configure @($notLoggedIn, $ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (Calls loginCalls) 1
  Equal (Calls probeCalls) 2
}
Check '로그인 뒤에도 인증 실패면 auth로 거절하고 반복 로그인하지 않음' {
  Configure @($expired, $expired)
  Equal (Failure { Confirm-GSCodeMcpConnection 'unused' $statusFile }).Code 'auth'
  Equal (Calls loginCalls) 1
}
Check 'invalid_client는 로그인 1회로 다시 등록되면 새 연결로 재검사 후 통과' {
  Configure @($invalidClient, $ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (Calls loginCalls) 1
  Equal (Calls probeCalls) 2
}
Check 'invalid_client가 로그인 뒤에도 남으면 토큰 만료와 구분해 안내하고 반복 로그인하지 않음' {
  Configure @($invalidClient, $invalidClient)
  $result = Failure { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal $result.Code 'client-rejected'
  if (-not $result.Message.Contains('로그인 앱 등록')) { throw 'Client registration guidance missing' }
  Equal (Calls loginCalls) 1
  Equal (Calls probeCalls) 2
}
Check '로그인 취소 시 재검사나 앱 실행으로 진행하지 않음' {
  Configure @($expired) $true
  Equal (Failure { Confirm-GSCodeMcpConnection 'unused' $statusFile }).Code 'login-cancelled'
  Equal (Calls probeCalls) 1
}
foreach ($case in @(@('certificate', $certificate), @('network', $network), @('timeout', $timeout), @('network', $notLoggedInOffline), @('unavailable', $serverError))) {
  Check ($case[0] + ' 장애는 원인대로 분류하고 로그인 창을 열지 않음') {
    Configure @($case[1])
    Equal (Failure { Confirm-GSCodeMcpConnection 'unused' $statusFile }).Code $case[0]
    Equal (Calls loginCalls) 0
  }
}
Check '규칙・템플릿・생성 도구 누락을 연결 성공으로 처리하지 않고 누락 도구를 안내' {
  Configure @($missing)
  $result = Failure { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal $result.Code 'missing-tools'
  if (-not $result.Message.Contains('create_project') -or $result.Message.Contains('get_rules,')) { throw 'Missing tool list is wrong' }
  Equal (Calls loginCalls) 0
}
Write-Host ($passed.ToString() + ' connection tests passed; fixtures: ' + $testRoot)
