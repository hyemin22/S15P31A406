$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Connection.psm1') -Force
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-mcp-tool-test-' + [Guid]::NewGuid().ToString('N'))
$bin = Join-Path $testRoot 'bin'
$bundle = Join-Path $testRoot 'bundle'
$workspace = Join-Path $testRoot 'workspace'
$null = New-Item -ItemType Directory -Path $bin, $workspace, (Join-Path $bundle 'windows') -Force
$record = Join-Path $testRoot 'calls.jsonl'
$passed = 0
function Check([string]$Name, [scriptblock]$Test) {
  try { & $Test; $script:passed++; Write-Host "PASS $Name" } catch { throw "$Name : $($_.Exception.Message)" }
}
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action | Out-Null } catch { $failed = $true }; if (-not $failed) { throw 'Expected rejection' } }
function Calls { if (Test-Path -LiteralPath $record) { return @(Get-Content -LiteralPath $record -Encoding UTF8).Count }; return 0 }

$fakeSource = @'
using System;
using System.IO;
using System.Text;
public class FakeCodex {
  public static void Main(string[] args) {
    Console.InputEncoding = new UTF8Encoding(false);
    Console.OutputEncoding = new UTF8Encoding(false);
    Console.Error.WriteLine("PRIVATE_FIXTURE_MUST_NOT_ESCAPE");
    string mode = Environment.GetEnvironmentVariable("GSCODE_MCP_TEST_MODE");
    if (args.Length > 0 && args[0] == "plugin") { Console.WriteLine("marketplace"); return; }
    if (args.Length > 0 && args[0] == "mcp") {
      if (mode == "config-error") { Console.WriteLine("PRIVATE_FIXTURE_MUST_NOT_ESCAPE"); Environment.Exit(7); }
      string host = mode == "wrong-server" ? "other.example.test" : "api.example.test";
      Console.WriteLine("[{\"name\":\"gscode-start\",\"transport\":{\"url\":\"https://" + host + "/mcp\"}}]");
      return;
    }
    string line;
    while ((line = Console.ReadLine()) != null) {
      if (line.Contains("turn/start")) Environment.Exit(19);
      if (line.Contains("initialize\"")) Console.WriteLine("{\"id\":0,\"result\":{}}");
      else if (line.Contains("thread/start")) Console.WriteLine("{\"id\":1,\"result\":{\"thread\":{\"id\":\"fixture-context\"}}}");
      else if (line.Contains("mcpServer/tool/call")) {
        File.AppendAllText(Environment.GetEnvironmentVariable("GSCODE_MCP_TEST_RECORD"), line + "\n", new UTF8Encoding(false));
        Console.WriteLine("{\"method\":\"notification\",\"params\":{}}");
        if (mode == "rpc-auth-error") { Console.WriteLine("{\"id\":2,\"error\":{\"message\":\"invalid_client PRIVATE_FIXTURE_MUST_NOT_ESCAPE\"}}"); continue; }
        if (mode == "rpc-network-error") { Console.WriteLine("{\"id\":2,\"error\":{\"message\":\"error sending request: connection refused PRIVATE_FIXTURE_MUST_NOT_ESCAPE\"}}"); continue; }
        if (mode == "rpc-error") { Console.WriteLine("{\"id\":2,\"error\":{\"message\":\"PRIVATE_FIXTURE_MUST_NOT_ESCAPE\"}}"); continue; }
        if (mode == "platform-error") { Console.WriteLine("{\"id\":2,\"result\":{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"ERR-RULE-03\"}]}}"); continue; }
        Console.WriteLine("{\"id\":2,\"result\":{\"isError\":false,\"content\":[],\"structuredContent\":{\"data\":{\"policySetVersion\":\"fixture-v1\",\"projectId\":42}}}}");
      }
    }
  }
}
'@
$fakeExe = Join-Path $bin 'codex.exe'
Add-Type -TypeDefinition $fakeSource -OutputAssembly $fakeExe -OutputType ConsoleApplication
Copy-Item -Path (Join-Path $PSScriptRoot '../windows/*') -Destination (Join-Path $bundle 'windows')
$appProbe=Join-Path $bundle 'windows/GSCode.Apps.psm1'
$escapedEngine=$fakeExe.Replace("'", "''")
[IO.File]::AppendAllText($appProbe, ("`nfunction Get-GSCodeChatGptEngine { return '" + $escapedEngine + "' }; Export-ModuleMember -Function *-GSCode*"), [Text.UTF8Encoding]::new($true))
$hashes = @{}
Get-ChildItem -LiteralPath (Join-Path $bundle 'windows') -File | ForEach-Object {
  $hashes['windows/' + $_.Name] = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
}
$manifest = @{schemaVersion=1; version='0.4.3'; portalUrl='https://portal.example.test'; mcpUrl='https://api.example.test/mcp'; gitlabUrl='https://gitlab.example.test'; files=$hashes}
[IO.File]::WriteAllText((Join-Path $bundle 'bundle.json'), ($manifest | ConvertTo-Json -Depth 10), [Text.UTF8Encoding]::new($false))
$argumentFile = Join-Path $workspace 'arguments.json'
[IO.File]::WriteAllText($argumentFile, '{"projectType":"frontend","note":"한글 & $()"}', [Text.UTF8Encoding]::new($false))
$oldPath = $env:PATH
$oldRecord = $env:GSCODE_MCP_TEST_RECORD
$oldMode = $env:GSCODE_MCP_TEST_MODE
function Invoke-Wrapper([string]$Tool = 'get_rules', [string]$InputFile = $argumentFile, [switch]$Approved) {
  $scriptPath = (Join-Path $bundle 'windows/Call-Mcp.ps1').Replace("'", "''")
  $quotedWorkspace = $workspace.Replace("'", "''")
  $quotedInput = $InputFile.Replace("'", "''")
  $approvalArg = if ($Approved) { '-CreationApproved' } else { '' }
  $scriptText = "Set-Location -LiteralPath '$quotedWorkspace'; & '$scriptPath' -Tool '$Tool' -ArgumentsFile '$quotedInput' $approvalArg"
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.EnvironmentVariables['CODEX_HOME'] = Join-Path $testRoot 'codex-home'
  $start.EnvironmentVariables['CLAUDE_CONFIG_DIR'] = Join-Path $testRoot 'claude-home'
  $start.EnvironmentVariables['CLAUDE_CODE_PLUGIN_CACHE_DIR'] = Join-Path $testRoot 'claude-home/plugins'
  $start.FileName = 'powershell.exe'
  $start.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand ' + [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($scriptText))
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(15000)) { $process.Kill(); throw 'Wrapper timed out' }
    $output = $outputTask.Result
    if (($output + $errorTask.Result).Contains('PRIVATE_FIXTURE_MUST_NOT_ESCAPE')) { throw 'Private CLI output escaped' }
    return [pscustomobject]@{ExitCode=$process.ExitCode; Result=($output | ConvertFrom-Json)}
  } finally { $process.Dispose() }
}
try {
  $env:PATH = $bin + ';' + $env:PATH
  $env:GSCODE_MCP_TEST_RECORD = $record
  $env:GSCODE_MCP_TEST_MODE = 'ready'
  Check '공식 JSON-RPC 호출·UTF-8 인자·알림 처리와 결과 전달' {
    $result = Invoke-GSCodeMcpTool $fakeExe 'get_rules' ([pscustomobject]@{note='한글 & $()'})
    Equal $result.structuredContent.data.policySetVersion 'fixture-v1'
    $call = Get-Content -LiteralPath $record -Encoding UTF8 | Select-Object -Last 1 | ConvertFrom-Json
    Equal $call.params.arguments.note '한글 & $()'
    Equal $call.params.server 'gscode-start'
    Equal $call.params.threadId 'fixture-context'
  }
  Check '승인 없는 생성과 허용 목록 밖 도구는 호출 전에 차단' {
    $before = Calls
    Reject { Invoke-GSCodeMcpTool $fakeExe 'create_project' @{} }
    Reject { Invoke-GSCodeMcpTool $fakeExe 'delete_project' @{} }
    Equal (Calls) $before
  }
  Check '플랫폼 오류는 성공으로 바꾸거나 자동 재시도하지 않음' {
    $env:GSCODE_MCP_TEST_MODE = 'platform-error'
    $before = Calls
    Equal (Invoke-GSCodeMcpTool $fakeExe 'get_rules' @{}).isError $true
    Equal (Calls) ($before + 1)
  }
  $env:GSCODE_MCP_TEST_MODE = 'ready'
  Check '실제 Call-Mcp 진입점의 서버 검사와 상대 입력 경로' {
    $run = Invoke-Wrapper -InputFile 'arguments.json'
    if ($run.ExitCode -ne 0) { throw ($run.Result | ConvertTo-Json -Depth 5 -Compress) }
    Equal $run.ExitCode 0
    Equal $run.Result.structuredContent.data.policySetVersion 'fixture-v1'
  }
  Check '실제 진입점은 생성 동의가 없으면 네트워크 호출하지 않음' {
    $before = Calls
    $run = Invoke-Wrapper -Tool create_project
    Equal $run.Result.isError $true
    Equal (Calls) $before
  }
  Check '승인 표시가 있는 생성은 같은 MCP로 정확히 한 번 호출' {
    $before = Calls
    $run = Invoke-Wrapper -Tool create_project -Approved
    Equal $run.ExitCode 0
    Equal $run.Result.structuredContent.data.projectId 42
    Equal (Calls) ($before + 1)
  }
  Check '작업 폴더 밖 입력 파일은 호출 전에 거절' {
    $outside = Join-Path $testRoot 'outside.json'
    [IO.File]::WriteAllText($outside, '{}')
    $before = Calls
    $run = Invoke-Wrapper -InputFile $outside
    Equal $run.Result.isError $true
    Equal (Calls) $before
  }
  # 호출 실패를 일반 문구 하나로 덮지 않고 안전한 분류(reason)로 구분한다.
  $expectedReasons = @{ 'wrong-server' = 'config'; 'config-error' = 'config'; 'rpc-error' = 'protocol'; 'rpc-auth-error' = 'client-rejected'; 'rpc-network-error' = 'network' }
  foreach ($mode in @('wrong-server','config-error','rpc-error','rpc-auth-error','rpc-network-error')) {
    Check ('실제 진입점 ' + $mode + ' 실패를 ' + $expectedReasons[$mode] + '로 분류하고 CLI 비밀 출력 차단') {
      $env:GSCODE_MCP_TEST_MODE = $mode
      $before = Calls
      $run = Invoke-Wrapper
      Equal $run.Result.isError $true
      Equal $run.Result.error.reason $expectedReasons[$mode]
      if ($mode -in @('wrong-server','config-error')) { Equal $run.Result.error.code 'ERR-LAUNCHER-MCP-CONFIG'; Equal (Calls) $before }
      else { Equal $run.Result.error.code 'ERR-LAUNCHER-MCP-CALL'; Equal (Calls) ($before + 1) }
    }
  }
} finally {
  $env:PATH = $oldPath
  $env:GSCODE_MCP_TEST_RECORD = $oldRecord
  $env:GSCODE_MCP_TEST_MODE = $oldMode
}
Write-Host "$passed MCP tool scenarios passed; fixtures: $testRoot"
