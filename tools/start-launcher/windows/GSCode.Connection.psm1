Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# 실패 분류마다 사용자에게 보여 줄 안전한 안내. 오류 원문·토큰·인증 URL은 담지 않는다.
$script:ConnectionFailureMessages = @{
  'engine-missing' = 'ChatGPT 앱에서 GSCode 연결을 확인하는 기능을 찾지 못했어요. ChatGPT 앱 설치 상태와 버전을 확인한 뒤 포털에서 다시 시작해 주세요.'
  'timeout' = 'GSCode 연결 확인 시간이 초과됐어요. 서버 응답과 네트워크 상태를 확인한 뒤 포털에서 다시 시작해 주세요.'
  'protocol' = 'ChatGPT 앱의 GSCode 연결 확인 응답을 읽지 못했어요. ChatGPT 앱 버전을 확인한 뒤 포털에서 다시 시작해 주세요.'
  'config' = 'ChatGPT 앱의 GSCode 연결 설정이 설치한 서버 주소와 달라요. 시작 도우미의 연결 설정을 확인해 주세요.'
  'auth' = '로그인한 뒤에도 GSCode 인증이 확인되지 않았어요. 로그인 창을 반복해서 열지 않았어요. 연결 동의 상태와 GSCode 인증 서버 상태를 확인해 주세요.'
  'client-rejected' = 'GSCode 인증 서버가 이 PC의 연결 등록(OAuth 클라이언트)을 인정하지 않아요(invalid_client). 일반적인 토큰 만료와 다른 문제라 로그인을 반복하지 않아요. 담당자에게 로그인 앱 등록과 GSCode 연결 설정 확인을 요청해 주세요.'
  'login-cancelled' = '로그인·연결 동의가 완료되지 않았어요. 포털에서 다시 시작한 뒤 열린 로그인 창에서 동의를 완료해 주세요.'
  'login-timeout' = '로그인·연결 동의 대기 시간이 지났어요. 포털에서 다시 시작해 주세요.'
  'certificate' = 'GSCode 서버 인증서를 확인하지 못했어요. 로그인 문제가 아니어서 로그인 창을 열지 않았어요. 회사 네트워크의 인증서·보안 프로그램 설정을 확인해 주세요.'
  'network' = 'GSCode 서버에 연결하지 못했어요. 로그인 문제가 아니어서 로그인 창을 열지 않았어요. 네트워크·프록시·방화벽 상태를 확인해 주세요.'
  'missing-tools' = '기획에 필요한 GSCode 기능을 모두 불러오지 못했어요(누락: {0}). GSCode 서버 버전과 연결 설정을 확인해 주세요.'
  'unavailable' = 'GSCode 서버가 기능 목록을 돌려주지 않았어요. 서버 상태를 확인한 뒤 포털에서 다시 시작해 주세요.'
}

function New-GSCodeConnectionError([string]$Code, [string]$Detail = '') {
  # 분류 코드는 Data에 넣어 상태 기록·호출 결과에서 다시 분류하지 않고 그대로 사용한다.
  $message = $script:ConnectionFailureMessages[$Code]
  if (-not $message) { $Code = 'unavailable'; $message = $script:ConnectionFailureMessages[$Code] }
  if ($message.Contains('{0}')) { $message = $message -f $Detail }
  $exception = [InvalidOperationException]::new($message)
  $exception.Data['gscodeFailure'] = $Code
  return $exception
}

function Get-GSCodeConnectionErrorCode($ErrorRecord) {
  $exception = if ($ErrorRecord -is [Management.Automation.ErrorRecord]) { $ErrorRecord.Exception } else { $ErrorRecord }
  while ($null -ne $exception) {
    if ($exception.Data -and $exception.Data.Contains('gscodeFailure')) { return [string]$exception.Data['gscodeFailure'] }
    $exception = $exception.InnerException
  }
  return $null
}

function Get-GSCodeConnectionErrorKind([string]$Text) {
  # 원문은 분류에만 쓰고 저장하거나 출력하지 않는다.
  if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
  # invalid_client는 토큰 만료가 아니라 인증 서버가 등록된 클라이언트를 모르는 상태다.
  if ($Text -match 'invalid_client') { return 'client-rejected' }
  # 인증서·네트워크·시간 초과는 재로그인으로 해결되지 않으므로 인증 오류보다 먼저 구분한다.
  if ($Text -match 'certificate|UnknownIssuer|\bx509\b|\btls\b|\bssl\b|self[- ]signed') { return 'certificate' }
  if ($Text -match 'timed out|timeout|deadline has elapsed') { return 'timeout' }
  if ($Text -match 'OAuth authorization required|invalid_grant|invalid_token|reauthenticationRequired|\b401\b|Unauthorized|not logged in') { return 'reauth' }
  if ($Text -match 'dns|failed to lookup|resolve|connection refused|connection reset|connection closed|unreachable|could not connect|failed to connect|error sending request|os error|network|proxy') { return 'network' }
  return 'unavailable'
}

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
  # .NET Framework는 표준 입력을 콘솔 입력 인코딩으로 열고 그 BOM을 바로 써 넣는다.
  # UTF-8 콘솔(BOM 포함)에서는 app-server가 첫 요청을 버려 응답 없이 시간 초과가 되므로 BOM 없는 UTF-8로 시작한다.
  $previousInputEncoding = $null
  try {
    if ([Console]::InputEncoding.GetPreamble().Length -gt 0) {
      $previousInputEncoding = [Console]::InputEncoding
      [Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
    }
  } catch { $previousInputEncoding = $null }
  try {
    try { $process = [Diagnostics.Process]::Start($start) } catch { throw (New-GSCodeConnectionError 'engine-missing') }
  } finally {
    if ($null -ne $previousInputEncoding) { try { [Console]::InputEncoding = $previousInputEncoding } catch { } }
  }
  $inputWriter = [IO.StreamWriter]::new($process.StandardInput.BaseStream, [Text.UTF8Encoding]::new($false))
  # 인코딩을 바꾸지 못해 BOM이 이미 들어갔다면 빈 줄로 끝내 첫 요청과 섞이지 않게 한다.
  if ($process.StandardInput.Encoding.GetPreamble().Length -gt 0) { $inputWriter.WriteLine(); $inputWriter.Flush() }
  # stderr에는 인증 URL 등이 들어갈 수 있어 출력하거나 상태 파일에 남기지 않는다.
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    function Send-ConnectionRequest($Request) {
      try {
        $inputWriter.WriteLine(($Request | ConvertTo-Json -Depth 20 -Compress))
        $inputWriter.Flush()
      } catch { throw (New-GSCodeConnectionError 'protocol') }
    }
    function Read-ConnectionResponse([int]$Id) {
      $timer = [Diagnostics.Stopwatch]::StartNew()
      while ($timer.ElapsedMilliseconds -lt $TimeoutMilliseconds) {
        $line = $process.StandardOutput.ReadLineAsync()
        if (-not $line.Wait([int][Math]::Max(1, $TimeoutMilliseconds - $timer.ElapsedMilliseconds))) { throw (New-GSCodeConnectionError 'timeout') }
        if ($null -eq $line.Result) { throw (New-GSCodeConnectionError 'protocol') }
        try { $response = $line.Result | ConvertFrom-Json } catch { throw (New-GSCodeConnectionError 'protocol') }
        if ($null -ne $response -and $response.PSObject.Properties['id'] -and $response.id -eq $Id) {
          if ($response.PSObject.Properties['error']) {
            # 연결·인증 오류는 원인별로 안내하고, 그 밖의 RPC 오류는 앱이 지원하지 않는 요청으로 본다.
            $text = if ($response.error -and $response.error.PSObject.Properties['message']) { [string]$response.error.message } else { '' }
            $kind = Get-GSCodeConnectionErrorKind $text
            if ($kind -notin @('client-rejected', 'reauth', 'certificate', 'timeout', 'network')) { $kind = 'protocol' }
            throw (New-GSCodeConnectionError $kind)
          }
          return $response.result
        }
      }
      throw (New-GSCodeConnectionError 'timeout')
    }
    Send-ConnectionRequest @{ id = 0; method = 'initialize'; params = @{ clientInfo = @{ name = 'gscode_start'; version = '0.4.8' }; capabilities = @{ experimentalApi = $true } } }
    $null = Read-ConnectionResponse 0
    Send-ConnectionRequest @{ method = 'initialized'; params = @{} }
    & $Operation
  } finally {
    try { $inputWriter.Close() } catch { }
    if (-not $process.WaitForExit(3000)) { try { $process.Kill() } catch { } }
    $process.Dispose()
  }
}

function Get-GSCodeMcpInventory([string]$CodexPath, [int]$TimeoutMilliseconds = 40000) {
  Invoke-GSCodeAppServer $CodexPath {
    Send-ConnectionRequest @{ id = 1; method = 'mcpServerStatus/list'; params = @{ serverName = 'gscode-start'; detail = 'toolsAndAuthOnly' } }
    $result = Read-ConnectionResponse 1
    if ($null -eq $result -or -not $result.PSObject.Properties['data']) { throw (New-GSCodeConnectionError 'protocol') }
    $servers = @($result.data | Where-Object { $_.name -eq 'gscode-start' })
    if ($servers.Count -ne 1) { throw (New-GSCodeConnectionError 'config') }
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
    if ($null -eq $context -or -not $context.PSObject.Properties['thread'] -or -not $context.thread.PSObject.Properties['id']) { throw (New-GSCodeConnectionError 'protocol') }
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
  try { $process = [Diagnostics.Process]::Start($start) } catch { throw (New-GSCodeConnectionError 'engine-missing') }
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit($TimeoutMilliseconds)) { try { $process.Kill() } catch { }; throw (New-GSCodeConnectionError 'timeout') }
    if ($process.ExitCode -ne 0) { throw (New-GSCodeConnectionError 'config') }
    try { $servers = $outputTask.Result | ConvertFrom-Json } catch { throw (New-GSCodeConnectionError 'config') }
    $matching = @($servers | Where-Object { $_.name -eq 'gscode-start' })
    if ($matching.Count -ne 1 -or -not $matching[0].PSObject.Properties['transport'] -or -not $matching[0].transport.PSObject.Properties['url']) { throw (New-GSCodeConnectionError 'config') }
    return [string]$matching[0].transport.url
  } finally { $process.Dispose() }
}

$script:RequiredPlanTools = @('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')

function Get-GSCodeMcpReadiness([string]$CodexPath) {
  # state: ready, reauth, client-rejected, certificate, timeout, network, unavailable, missing-tools
  $server = Get-GSCodeMcpInventory $CodexPath
  $errorText = if ($server.PSObject.Properties['toolsError'] -and $null -ne $server.toolsError) { [string]$server.toolsError } else { '' }
  $kind = Get-GSCodeConnectionErrorKind $errorText
  # TLS·네트워크·시간 초과는 로그인하지 않은 상태여도 재로그인으로 해결하지 않는다.
  if ($kind -in @('certificate', 'network', 'timeout', 'client-rejected', 'reauth')) { return [pscustomobject]@{ state = $kind; missingTools = @() } }
  $authStatus = if ($server.PSObject.Properties['authStatus']) { [string]$server.authStatus } else { '' }
  if ($authStatus -eq 'notLoggedIn') { return [pscustomobject]@{ state = 'reauth'; missingTools = @() } }
  if ($kind) { return [pscustomobject]@{ state = 'unavailable'; missingTools = @() } }
  $available = if ($server.PSObject.Properties['tools'] -and $null -ne $server.tools) { @($server.tools.PSObject.Properties.Name) } else { @() }
  $missing = @($script:RequiredPlanTools | Where-Object { $_ -notin $available })
  return [pscustomobject]@{ state = $(if ($missing.Count) { 'missing-tools' } else { 'ready' }); missingTools = $missing }
}

function Invoke-GSCodeMcpLogin([string]$CodexPath, [int]$TimeoutMilliseconds = 300000) {
  # 공식 로그인 명령만 사용한다. 출력에는 인증 URL이 있을 수 있어 읽어서 버리기만 한다.
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $CodexPath
  $start.Arguments = 'mcp login gscode-start'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  try { $process = [Diagnostics.Process]::Start($start) } catch { throw (New-GSCodeConnectionError 'engine-missing') }
  $outputTask = $process.StandardOutput.ReadToEndAsync()
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit($TimeoutMilliseconds)) { try { $process.Kill() } catch { }; throw (New-GSCodeConnectionError 'login-timeout') }
    if ($process.ExitCode -ne 0) { throw (New-GSCodeConnectionError 'login-cancelled') }
  } finally { $process.Dispose() }
}

function Confirm-GSCodeMcpConnection([string]$CodexPath, [string]$StatusPath) {
  Write-GSCodeJson $StatusPath @{ state = 'checking'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $readiness = Get-GSCodeMcpReadiness $CodexPath
  # 로그인으로 복구할 수 있는 인증 오류만 공식 로그인 경로로 한 번 처리한다.
  # invalid_client도 인증 서버의 등록이 사라진 경우 새 로그인에서 다시 등록되므로 한 번은 시도한다.
  if ($readiness.state -in @('reauth', 'client-rejected')) {
    Write-GSCodeJson $StatusPath @{ state = 'connecting'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Invoke-GSCodeMcpLogin $CodexPath
    # 브라우저 로그인 성공도 도구 연결 성공과 다르므로, 새로운 연결로 반드시 다시 검사한다.
    Write-GSCodeJson $StatusPath @{ state = 'checking'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    $readiness = Get-GSCodeMcpReadiness $CodexPath
  }
  switch ($readiness.state) {
    'ready' { return }
    'reauth' { throw (New-GSCodeConnectionError 'auth') }
    'missing-tools' { throw (New-GSCodeConnectionError 'missing-tools' (@($readiness.missingTools) -join ', ')) }
    default { throw (New-GSCodeConnectionError $readiness.state) }
  }
}

Export-ModuleMember -Function *-GSCode*
