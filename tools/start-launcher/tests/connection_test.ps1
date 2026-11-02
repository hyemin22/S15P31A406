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
    string line;
    while ((line = Console.ReadLine()) != null) {
      if (line.Contains("initialize\"")) { Console.WriteLine("{\"id\":0,\"result\":{}}"); }
      else if (line.Contains("mcpServerStatus/list")) {
        string mode = Environment.GetEnvironmentVariable("GSCODE_TEST_MODE");
        if (mode == "timeout") { Thread.Sleep(3000); return; }
        if (mode == "exit") return;
        if (mode == "malformed") { Console.WriteLine("PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE"); return; }
        Console.WriteLine("{\"method\":\"notification\",\"params\":{}}");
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
  foreach ($mode in @('rpc-error', 'exit', 'timeout', 'malformed')) {
    $env:GSCODE_TEST_MODE = $mode
    Check ('연결 ' + $mode + ' 실패 시 성공하지 않고 비밀 stdout/stderr를 노출하지 않음') {
      $message = ''
      try { Get-GSCodeMcpInventory $fakeExe 250 | Out-Null } catch { $message = $_.Exception.Message }
      if (-not $message -or $message.Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE')) { throw 'Failure was hidden or private output escaped' }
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
      try { Invoke-GSCodeMcpLogin $fakeExe 250 } catch { $message = $_.Exception.Message }
      if (-not $message -or $message.Contains('PRIVATE_FIXTURE_VALUE_MUST_NOT_ESCAPE')) { throw 'Login failure hidden or private output escaped' }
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
    if ($script:cancelLogin) { throw 'fixture login cancelled' }
  }
}
$toolMap = [ordered]@{}
foreach ($name in @('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')) { $toolMap[$name] = @{} }
$ready = [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]$toolMap; toolsError = $null }
$expired = [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]@{}; toolsError = 'failed to refresh OAuth tokens: OAuth authorization required' }
$offline = [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]@{}; toolsError = 'OAuth metadata discovery failed: certificate verify failed' }
$missing = [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]@{ get_rules = @{} }; toolsError = $null }
function Configure($Inventories, [bool]$Cancel = $false) {
  & $connection { param($Values, $Cancel) $script:inventories = @($Values); $script:probeCalls = 0; $script:loginCalls = 0; $script:cancelLogin = $Cancel } $Inventories $Cancel
}
$statusFile = Join-Path $testRoot 'connection.status.json'
Check '기획 도구가 실제로 모두 있으면 재로그인하지 않음' {
  Configure @($ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (& $connection { $script:loginCalls }) 0
}
Check '등록은 oAuth여도 만료됐으면 로그인 1회 뒤 새 연결로 재검사' {
  Configure @($expired, $ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (& $connection { $script:loginCalls }) 1
  Equal (& $connection { $script:probeCalls }) 2
}
Check '로그인 뒤에도 연결 실패면 기획 실행을 거절하고 반복 로그인하지 않음' {
  Configure @($expired, $expired)
  Reject { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal (& $connection { $script:loginCalls }) 1
}
Check '저장된 OAuth 클라이언트가 유효하지 않으면 로그인 후 실제 연결을 재검사' {
  $invalidClient = [pscustomobject]@{ name = 'gscode-start'; authStatus = 'oAuth'; tools = [pscustomobject]@{}; toolsError = 'OAuth token refresh failed: Server returned error response: invalid_client' }
  Configure @($invalidClient, $ready)
  Confirm-GSCodeMcpConnection 'unused' $statusFile
  Equal (& $connection { $script:loginCalls }) 1
  Equal (& $connection { $script:probeCalls }) 2
}
Check '로그인 취소 시 재검사나 앱 실행으로 진행하지 않음' {
  Configure @($expired) $true
  Reject { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal (& $connection { $script:probeCalls }) 1
}
Check '인증서・네트워크 장애에서는 로그인 창을 반복해서 열지 않음' {
  Configure @($offline)
  Reject { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal (& $connection { $script:loginCalls }) 0
}
Check '규칙・템플릿・생성 도구 누락을 연결 성공으로 처리하지 않음' {
  Configure @($missing)
  Reject { Confirm-GSCodeMcpConnection 'unused' $statusFile }
  Equal (& $connection { $script:loginCalls }) 0
}
Write-Host ($passed.ToString() + ' connection tests passed; fixtures: ' + $testRoot)
