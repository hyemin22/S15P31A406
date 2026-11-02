Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Invoke-GSCodeAppServer([string]$CodexPath, [scriptblock]$Operation, [int]$TimeoutMilliseconds = 40000) {
  # 공식 app-server가 저장된 자격 증명으로 실제 MCP 도구를 탐색한다. 인증 파일은 읽지 않는다.
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $CodexPath
  $start.Arguments = 'app-server --listen stdio://'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardInput = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $inputWriter = [IO.StreamWriter]::new($process.StandardInput.BaseStream, [Text.UTF8Encoding]::new($false))
  # stderr에는 인증 URL 등이 들어갈 수 있어 출력하거나 상태 파일에 남기지 않는다.
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    function Send-ConnectionRequest($Request) {
      $inputWriter.WriteLine(($Request | ConvertTo-Json -Depth 20 -Compress))
      $inputWriter.Flush()
    }
    function Read-ConnectionResponse([int]$Id) {
      $timer = [Diagnostics.Stopwatch]::StartNew()
      while ($timer.ElapsedMilliseconds -lt $TimeoutMilliseconds) {
        $line = $process.StandardOutput.ReadLineAsync()
        if (-not $line.Wait([int][Math]::Max(1, $TimeoutMilliseconds - $timer.ElapsedMilliseconds))) {
          throw 'GSCode 연결 확인 시간이 초과됐어요. 서버와 네트워크를 확인한 뒤 다시 시작해 주세요.'
        }
        if ($null -eq $line.Result) { throw 'GSCode 연결 확인이 중단됐어요. Codex를 업데이트한 뒤 다시 시작해 주세요.' }
        try { $response = $line.Result | ConvertFrom-Json } catch { throw 'Codex 연결 확인 응답을 읽지 못했어요. Codex를 업데이트한 뒤 다시 시작해 주세요.' }
        if ($response.PSObject.Properties['id'] -and $response.id -eq $Id) {
          if ($response.PSObject.Properties['error']) { throw 'Codex가 실제 연결 확인을 지원하지 않아요. Codex를 업데이트한 뒤 다시 시작해 주세요.' }
          return $response.result
        }
      }
      throw 'GSCode 연결 확인 시간이 초과됐어요. 다시 시작해 주세요.'
    }
    Send-ConnectionRequest @{ id = 0; method = 'initialize'; params = @{ clientInfo = @{ name = 'gscode_start'; version = '0.4.8' }; capabilities = @{ experimentalApi = $true } } }
    $null = Read-ConnectionResponse 0
    Send-ConnectionRequest @{ method = 'initialized'; params = @{} }
    & $Operation
  } finally {
    try { $inputWriter.Close() } catch { }
    if (-not $process.WaitForExit(3000)) { $process.Kill() }
    $process.Dispose()
  }
}

function Get-GSCodeMcpInventory([string]$CodexPath, [int]$TimeoutMilliseconds = 40000) {
  Invoke-GSCodeAppServer $CodexPath {
    Send-ConnectionRequest @{ id = 1; method = 'mcpServerStatus/list'; params = @{ serverName = 'gscode-start'; detail = 'toolsAndAuthOnly' } }
    $result = Read-ConnectionResponse 1
    if (-not $result.PSObject.Properties['data']) { throw 'GSCode 연결 확인 응답이 올바르지 않아요. Codex를 업데이트해 주세요.' }
    $servers = @($result.data | Where-Object { $_.name -eq 'gscode-start' })
    if ($servers.Count -ne 1) { throw 'GSCode 연결을 찾지 못했어요. 시작 도우미를 다시 설치해 주세요.' }
    return $servers[0]
  } $TimeoutMilliseconds
}

function Invoke-GSCodeMcpTool {
  param(
    [string]$CodexPath,
    [ValidateSet('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')][string]$Tool,
    $ToolArguments,
    [switch]$CreationApproved
  )
  if ($Tool -eq 'create_project' -and -not $CreationApproved) { throw '프로젝트 생성은 기획 요약을 보여 주고 사용자가 이대로 만들기를 선택한 뒤에만 요청할 수 있어요.' }
  Invoke-GSCodeAppServer $CodexPath {
    # API 컨텍스트만 만들며 turn/start, LLM 실행, 기획 대화 복제는 하지 않는다.
    Send-ConnectionRequest @{ id = 1; method = 'thread/start'; params = @{ cwd = (Get-Location).Path; ephemeral = $true; sandbox = 'read-only' } }
    $context = Read-ConnectionResponse 1
    if (-not $context.PSObject.Properties['thread'] -or -not $context.thread.PSObject.Properties['id']) { throw 'MCP 호출 컨텍스트를 준비하지 못했어요.' }
    Send-ConnectionRequest @{ id = 2; method = 'mcpServer/tool/call'; params = @{ threadId = $context.thread.id; server = 'gscode-start'; tool = $Tool; arguments = $ToolArguments } }
    return (Read-ConnectionResponse 2)
  }
}

function Get-GSCodeMcpServerUrl([string]$CodexPath, [int]$TimeoutMilliseconds = 15000) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $CodexPath
  $start.Arguments = 'mcp list --json'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit($TimeoutMilliseconds)) { $process.Kill(); throw 'GSCode 연결 설정 조회 시간이 초과됐어요.' }
    if ($process.ExitCode -ne 0) { throw 'GSCode 연결 설정을 읽지 못했어요.' }
    try { $servers = $outputTask.Result | ConvertFrom-Json } catch { throw 'GSCode 연결 설정 응답을 읽지 못했어요.' }
    $matching = @($servers | Where-Object { $_.name -eq 'gscode-start' })
    if ($matching.Count -ne 1 -or -not $matching[0].PSObject.Properties['transport'] -or -not $matching[0].transport.PSObject.Properties['url']) { throw 'GSCode HTTP 연결을 찾지 못했어요.' }
    return [string]$matching[0].transport.url
  } finally { $process.Dispose() }
}

function Get-GSCodeMcpReadiness([string]$CodexPath) {
  $server = Get-GSCodeMcpInventory $CodexPath
  $errorText = if ($server.PSObject.Properties['toolsError']) { [string]$server.toolsError } else { '' }
  # TLS/네트워크 장애는 재로그인으로 해결하지 않는다. 로그인 복구는 명확한 인증 오류에만 한다.
  if ($server.authStatus -eq 'notLoggedIn' -or $errorText -match 'OAuth authorization required|invalid_grant|invalid_token|invalid_client|reauthenticationRequired') {
    return [pscustomobject]@{ state = 'reauth'; missingTools = @() }
  }
  if ($errorText) { return [pscustomobject]@{ state = 'unavailable'; missingTools = @() } }
  $required = @('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')
  $available = if ($server.PSObject.Properties['tools'] -and $null -ne $server.tools) { @($server.tools.PSObject.Properties.Name) } else { @() }
  $missing = @($required | Where-Object { $_ -notin $available })
  return [pscustomobject]@{ state = $(if ($missing.Count) { 'missingTools' } else { 'ready' }); missingTools = $missing }
}

function Invoke-GSCodeMcpLogin([string]$CodexPath, [int]$TimeoutMilliseconds = 300000) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $CodexPath
  $start.Arguments = 'mcp login gscode-start'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $process = [Diagnostics.Process]::Start($start)
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit($TimeoutMilliseconds)) { $process.Kill(); throw '로그인·연결 동의 대기 시간이 지났어요. 포털에서 다시 시작해 주세요.' }
    if ($process.ExitCode -ne 0) { throw '로그인·연결 동의를 완료하지 못했어요. 포털에서 다시 시작해 주세요.' }
  } finally { $process.Dispose() }
}

function Confirm-GSCodeMcpConnection([string]$CodexPath, [string]$StatusPath) {
  Write-GSCodeJson $StatusPath @{ state = 'checking'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $readiness = Get-GSCodeMcpReadiness $CodexPath
  if ($readiness.state -eq 'reauth') {
    Write-GSCodeJson $StatusPath @{ state = 'connecting'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Invoke-GSCodeMcpLogin $CodexPath
    # 브라우저 로그인 성공도 도구 연결 성공과 다르므로, 새로운 연결로 반드시 다시 검사한다.
    Write-GSCodeJson $StatusPath @{ state = 'checking'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    $readiness = Get-GSCodeMcpReadiness $CodexPath
  }
  switch ($readiness.state) {
    'ready' { return }
    'reauth' { throw '로그인 후에도 GSCode에 연결하지 못했어요. 연결 동의와 서버 상태를 확인한 뒤 다시 시작해 주세요.' }
    'missingTools' { throw '기획에 필요한 GSCode 기능을 불러오지 못했어요. 서버 버전과 연결 설정을 확인한 뒤 다시 시작해 주세요.' }
    default { throw 'GSCode 서버에 연결하지 못했어요. 서버·네트워크·로컬 인증서를 확인해 주세요. Codex 앱이 이미 열려 있었다면 완전히 종료한 뒤 다시 연결해 주세요.' }
  }
}

Export-ModuleMember -Function *-GSCode*
