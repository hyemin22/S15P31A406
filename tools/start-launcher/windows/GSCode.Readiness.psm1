Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Apps.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.Wsl.psm1')

# Read-only probes. The result listener binds only to IPv4 loopback for one request.
function Get-GSCodeCheckStatus([scriptblock]$Probe) {
  try {
    if (& $Probe) { return 'detected' }
    return 'notDetected'
  } catch { return 'unknown' }
}

function Test-GSCodeCheckCommand([string]$Name, [string[]]$Paths) {
  if (Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue) { return $true }
  foreach ($path in $Paths) {
    if (Test-Path -LiteralPath $path -PathType Leaf -ErrorAction Stop) { return $true }
  }
  return $false
}

function Get-GSCodeCheckWslStatus($State = $null) {
  try {
    if ($null -eq $State) { $State = Get-GSCodeWslState }
    switch ($State.state) {
      'ready' { return 'detected' }
      'notReady' { return 'notDetected' }
      'unsupported' { return 'notDetected' }
      default { return 'unknown' }
    }
  } catch { return 'unknown' }
}

function Get-GSCodeCheckReport($WslState = $null) {
  $local = $env:LOCALAPPDATA
  $programs = $env:ProgramFiles
  $profileDirectory = $env:USERPROFILE
  $tools = [ordered]@{
    codexDesktop = Get-GSCodeCheckStatus {
      Test-GSCodeDesktopApp 'codex'
    }
    claudeDesktop = Get-GSCodeCheckStatus {
      Test-GSCodeDesktopApp 'claude'
    }
    git = Get-GSCodeCheckStatus {
      Test-GSCodeCheckCommand 'git' @("$local/Programs/Git/cmd/git.exe", "$programs/Git/cmd/git.exe")
    }
    wsl = Get-GSCodeCheckWslStatus $WslState
    docker = Get-GSCodeCheckStatus {
      Test-GSCodeCheckCommand 'docker' @("$local/Programs/DockerDesktop/resources/bin/docker.exe", "$programs/Docker/Docker/resources/bin/docker.exe")
    }
  }
  return [ordered]@{ schemaVersion = 2; checkedAt = [DateTimeOffset]::UtcNow.ToString('o'); tools = $tools; supportsPlanProgress = $true }
}

function Read-GSCodeCheckHeaders($Stream, [switch]$AllowIdentityBody) {
  $Stream.ReadTimeout = 250
  $bytes = New-Object 'Collections.Generic.List[byte]'
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($bytes.Count -lt 8192 -and $timer.Elapsed.TotalMilliseconds -lt 1500) {
    $value = $Stream.ReadByte()
    if ($value -lt 0 -or $value -gt 127) { throw 'Invalid header' }
    $bytes.Add([byte]$value)
    $n = $bytes.Count
    if ($n -ge 4 -and $bytes[$n-4] -eq 13 -and $bytes[$n-3] -eq 10 -and $bytes[$n-2] -eq 13 -and $bytes[$n-1] -eq 10) {
      $lines = [Text.Encoding]::ASCII.GetString($bytes.ToArray()) -split "`r`n"
      if ($lines[0] -notmatch '^(GET|POST|OPTIONS) (/[^ ]*) HTTP/1\.[01]$') { throw 'Invalid request' }
      $method = $Matches[1]; $path = $Matches[2]
      $headers = @{}
      foreach ($line in $lines[1..($lines.Count-1)]) {
        if (-not $line) { continue }
        if ($line -notmatch '^([A-Za-z0-9-]+):[ \t]*([^\r\n]*)$') { throw 'Invalid header' }
        $name = $Matches[1].ToLowerInvariant(); $value = $Matches[2].Trim()
        if ($headers.ContainsKey($name)) { throw 'Duplicate header' }
        $headers[$name] = $value
      }
      if ($headers.ContainsKey('transfer-encoding')) { throw 'Body not allowed' }
      if ($headers.ContainsKey('content-length') -and $headers['content-length'] -ne '0') {
        if (-not $AllowIdentityBody -or $method -ne 'POST' -or $path -cnotmatch '^/check/[0-9a-f-]{36}/identity$' -or
            $headers['content-length'] -notmatch '^[1-9][0-9]{0,3}$' -or [int]$headers['content-length'] -gt 4096 -or
            $headers['content-type'] -cnotmatch '^application/x-www-form-urlencoded(?:;charset=UTF-8)?$') { throw 'Body not allowed' }
      }
      return @{ method = $method; path = $path; headers = $headers }
    }
  }
  throw 'Header too large or slow'
}

function Send-GSCodeCheckResponse($Stream, [int]$Status, [string]$Body, [string]$Origin = '') {
  $bodyBytes = [Text.Encoding]::UTF8.GetBytes($Body)
  $headers = "HTTP/1.1 $Status Result`r`nContent-Type: application/json; charset=utf-8`r`nContent-Length: $($bodyBytes.Length)`r`nConnection: close`r`nCache-Control: no-store`r`nX-Content-Type-Options: nosniff`r`n"
  if ($Origin) { $headers += "Access-Control-Allow-Origin: $Origin`r`nVary: Origin`r`nAccess-Control-Allow-Methods: GET, POST`r`nAccess-Control-Allow-Headers: Cache-Control, Pragma`r`nAccess-Control-Allow-Private-Network: true`r`n" }
  $headerBytes = [Text.Encoding]::ASCII.GetBytes($headers + "`r`n")
  $Stream.WriteTimeout = 1000
  $Stream.Write($headerBytes, 0, $headerBytes.Length)
  $Stream.Write($bodyBytes, 0, $bodyBytes.Length)
  $Stream.Flush()
}

function Test-GSCodeIdentityClientClosed($Connection) {
  try { return $Connection.Client.Poll(0, [Net.Sockets.SelectMode]::SelectRead) -and $Connection.Client.Available -eq 0 }
  catch { return $true }
}

function Receive-GSCodeIdentityCancel($Listener, [string]$HostHeader, [string]$Origin, [string]$Path) {
  if (-not $Listener.Pending()) { return $false }
  $connection = $Listener.AcceptTcpClient()
  try {
    $stream = $connection.GetStream()
    $http = Read-GSCodeCheckHeaders $stream
    if ($http.headers['host'] -cne $HostHeader -or $http.headers['origin'] -cne $Origin -or $http.path -cne $Path) { Send-GSCodeCheckResponse $stream 403 '{}'; return $false }
    if ($http.method -eq 'OPTIONS' -and $http.headers['access-control-request-method'] -ceq 'POST') {
      $extra = @()
      if ($http.headers.ContainsKey('access-control-request-headers')) { $extra = @($http.headers['access-control-request-headers'].ToLowerInvariant().Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ -notin @('cache-control','pragma') }) }
      if ($extra.Count) { Send-GSCodeCheckResponse $stream 403 '{}'; return $false }
      Send-GSCodeCheckResponse $stream 204 '' $Origin
      return $false
    }
    if ($http.method -ne 'POST') { Send-GSCodeCheckResponse $stream 403 '{}'; return $false }
    Send-GSCodeCheckResponse $stream 200 '{}' $Origin
    return $true
  } catch { return $false } finally { $connection.Dispose() }
}

function Receive-GSCodeLauncherGitIdentity($Listener, $Connection, [string]$Root, [string]$Ticket, $Request, [string]$Verifier, [string]$Origin) {
  # 원격 조회는 별도 runspace에서 읽기만 수행한다. 취소를 확인한 주 스레드만 파일을 저장한다.
  $worker = [PowerShell]::Create()
  $operation = $null
  try {
    $null = $worker.AddScript({
      param($Root, $Ticket, $RequestId, $Verifier)
      $ErrorActionPreference = 'Stop'
      Import-Module (Join-Path $Root 'windows/GSCode.Launcher.psm1')
      Get-GSCodeLauncherGitIdentity $Root $Ticket $RequestId $Verifier
    }).AddArgument($Root).AddArgument($Ticket).AddArgument($Request.requestId).AddArgument($Verifier)
    $operation = $worker.BeginInvoke()
    $cancelled = $false
    $cancelPath = '/check/' + $Request.requestId + '/identity/cancel'
    $hostHeader = '127.0.0.1:' + $Request.port
    while (-not $operation.IsCompleted) {
      if ((Test-GSCodeIdentityClientClosed $Connection) -or (Receive-GSCodeIdentityCancel $Listener $hostHeader $Origin $cancelPath)) { $cancelled = $true; break }
      Start-Sleep -Milliseconds 20
    }
    while (-not $cancelled -and $Listener.Pending()) { $cancelled = Receive-GSCodeIdentityCancel $Listener $hostHeader $Origin $cancelPath }
    if ($cancelled -or (Test-GSCodeIdentityClientClosed $Connection)) { $Listener.Stop(); return $null }
    $result = $worker.EndInvoke($operation)
    if ($worker.HadErrors -or $result.Count -ne 1) { throw 'Git 작성자 조회에 실패했어요. 설치 여부 확인을 다시 눌러 주세요.' }
    return $result[0]
  } finally {
    if ($null -ne $operation -and -not $operation.IsCompleted) { $Listener.Stop(); $null = $worker.BeginStop($null, $null) }
    $worker.Dispose()
  }
}

function Stop-GSCodePlanningProcess([string]$StatusPath, $ExpectedProcess) {
  $guard = [IO.File]::Open(($StatusPath + '.launch.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
  try {
    $status = Get-Content -LiteralPath $StatusPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($status.state -in @('opening', 'requested', 'failed', 'startFailed', 'cancelled')) { return }
    $processPath = $StatusPath.Replace('.status.json', '.process.json')
    if (-not (Test-Path -LiteralPath $processPath)) { throw 'Worker record unavailable' }
    $record = Get-Content -LiteralPath $processPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($null -eq $ExpectedProcess -or $record.processId -ne $ExpectedProcess.processId -or $record.startedAt -ne $ExpectedProcess.startedAt) { return }
    $worker = Get-Process -Id $record.processId -ErrorAction SilentlyContinue
    if ($worker -and $worker.StartTime.ToUniversalTime().Ticks.ToString() -eq $record.startedAt) {
      & taskkill.exe /PID $record.processId /T /F | Out-Null
      if ($LASTEXITCODE -ne 0 -and (Get-Process -Id $record.processId -ErrorAction SilentlyContinue)) { throw 'Worker cancellation failed' }
    }
    Write-GSCodeJson $StatusPath @{ state = 'cancelled'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  } finally { $guard.Dispose() }
}

function Test-GSCodeReadinessOrigin([string]$Origin) {
  # 읽기 전용 설치 확인의 공통 정책. 설치 출처나 DNS 해석 결과를 신뢰하지 않는다.
  $uri = $null
  if (-not [Uri]::TryCreate($Origin, [UriKind]::Absolute, [ref]$uri)) { return $false }
  # PS 5.1의 Uri는 IPv6를 확장하므로 브라우저가 보내는 Origin의 정확한 형식도 검사한다.
  return $Origin -ceq 'https://gscode.co.kr' -or $Origin -cmatch '^https?://(?:localhost|gscode\.localhost|127\.0\.0\.1|\[::1\])(?::[0-9]{1,5})?$'
}

function Invoke-GSCodeCheckServer([string]$PortalUrl, $Request, $Report, [ValidateRange(1, 600)][int]$TimeoutSeconds = 90, [string]$StatusPath = '', [scriptblock]$OnStart, [switch]$InstallationCheck, [string]$IdentityRoot = '') {
  $portal = $null
  if ($InstallationCheck) {
    if ($StatusPath -or $OnStart) { throw 'Installation check must be read-only' }
  } elseif (-not [Uri]::TryCreate($PortalUrl, [UriKind]::Absolute, [ref]$portal) -or $portal.UserInfo -or $portal.Query -or $portal.Fragment -or ($portal.Scheme -ne 'https' -and -not ($portal.Scheme -eq 'http' -and $portal.Host -in @('localhost', '127.0.0.1')))) { throw 'Invalid portal URL' }
  if ($Request.requestId -notmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' -or $Request.client -notin @('codex', 'claude') -or ($Request.port -ne 48731 -and $Request.port -lt 49152) -or $Request.port -gt 65535) { throw 'Invalid check request' }
  $origin = if ($InstallationCheck) { '' } else { $portal.GetLeftPart([UriPartial]::Authority) }
  $path = '/check/' + $Request.requestId
  $identityPath = $path + '/identity'
  $identityOrigin = ''; $verifier = ''; $challenge = ''; $identityRequested = $false
  if ($InstallationCheck -and $IdentityRoot) {
    try {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
      $config = Get-GSCodeConfig $IdentityRoot
      $identityOrigin = ([Uri]$config.portalUrl).GetLeftPart([UriPartial]::Authority)
      $random = [Security.Cryptography.RandomNumberGenerator]::Create()
      try { $bytes = New-Object byte[] 32; $random.GetBytes($bytes) } finally { $random.Dispose() }
      $verifier = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+','-').Replace('/','_')
      $sha = [Security.Cryptography.SHA256]::Create()
      try { $challenge = [Convert]::ToBase64String($sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($verifier))).TrimEnd('=').Replace('+','-').Replace('/','_') } finally { $sha.Dispose() }
    } catch { $identityOrigin = ''; $verifier = '' }
  }
  $hostHeader = '127.0.0.1:' + $Request.port
  $body = @{ requestId = $Request.requestId; client = $Request.client; report = $Report } | ConvertTo-Json -Depth 4 -Compress
  $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, [int]$Request.port)
  $listener.Server.ExclusiveAddressUse = $true
  $timer = [Diagnostics.Stopwatch]::StartNew()
  try {
    # No URL ACL, firewall rule, wildcard bind, or replacement of another listener.
    try { $listener.Start(8) } catch {
      $cause = $_.Exception
      while ($cause.InnerException) { $cause = $cause.InnerException }
      if ($cause -is [Net.Sockets.SocketException] -and $cause.SocketErrorCode -eq [Net.Sockets.SocketError]::AddressAlreadyInUse) {
        throw '이전 확인 작업이 실행 중이거나 연결 포트를 사용 중이에요. 열린 로그인·안내 창을 확인하고 작업이 끝난 뒤 다시 시도해 주세요.'
      }
      throw '로컬 상태 확인 연결을 열지 못했어요. 잠시 후 다시 시도해 주세요. 계속되면 담당자에게 문의해 주세요.'
    }
    $alreadyRunning = $false
    if ($OnStart) {
      try { $started = & $OnStart; $alreadyRunning = $started -is [bool] -and -not $started } catch {
        if (-not $StatusPath) { throw }
        # 원인은 로컬에만 보관하고 브라우저에는 시작 실패 상태만 전달한다.
        Write-GSCodeJson $StatusPath @{ state = 'startFailed'; updatedAt = [DateTime]::UtcNow.ToString('o'); message = $_.Exception.Message }
      }
    }
    $ownedProcess = $null
    if ($StatusPath -and -not $alreadyRunning) {
      $ownedPath = $StatusPath.Replace('.status.json', '.process.json')
      if (Test-Path -LiteralPath $ownedPath) { $ownedProcess = Get-Content -LiteralPath $ownedPath -Raw -Encoding UTF8 | ConvertFrom-Json }
    }
    $lastContact = 0.0
    $contacted = $false
    while ($timer.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
      if ($StatusPath -and -not $alreadyRunning -and $timer.Elapsed.TotalSeconds - $lastContact -gt $(if ($contacted) { 30 } else { 60 })) {
        Stop-GSCodePlanningProcess $StatusPath $ownedProcess
        return
      }
      if (-not $listener.Pending()) { Start-Sleep -Milliseconds 40; continue }
      $connection = $listener.AcceptTcpClient()
      try {
        $stream = $connection.GetStream()
        try { $http = Read-GSCodeCheckHeaders $stream -AllowIdentityBody:($identityOrigin -ne '') } catch {
          try { Send-GSCodeCheckResponse $stream 400 '{}' } catch { }
          continue
        }
        $requestOrigin = [string]$http.headers['origin']
        $allowedOrigin = if ($InstallationCheck) { Test-GSCodeReadinessOrigin $requestOrigin } else { $requestOrigin -ceq $origin }
        $identityRoute = $InstallationCheck -and $http.path -ceq $identityPath
        $identityCancel = $InstallationCheck -and $http.path -ceq ($identityPath + '/cancel')
        if ($http.headers['host'] -cne $hostHeader -or -not $allowedOrigin -or
            ($http.path -cne $path -and -not $identityRoute -and -not $identityCancel -and -not ($StatusPath -and $http.path -ceq ($path + '/cancel'))) -or
            (($identityCancel -or ($identityRoute -and $http.method -eq 'POST')) -and ($requestOrigin -cne $identityOrigin -or -not $identityRequested))) {
          Send-GSCodeCheckResponse $stream 403 '{}'
          continue
        }
        if ($http.method -eq 'OPTIONS') {
          $requestedHeaders = @()
          if ($http.headers.ContainsKey('access-control-request-headers')) { $requestedHeaders = @($http.headers['access-control-request-headers'].ToLowerInvariant().Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ -notin @('cache-control', 'pragma') }) }
          $allowedMethods = if ($identityRoute -and $requestOrigin -ceq $identityOrigin) { @('GET','POST') } elseif ($identityCancel -or ($StatusPath -and $http.path -ceq ($path + '/cancel'))) { @('POST') } else { @('GET') }
          if ($http.headers['access-control-request-method'] -cnotin $allowedMethods -or $requestedHeaders.Count -gt 0) { Send-GSCodeCheckResponse $stream 403 '{}'; continue }
          Send-GSCodeCheckResponse $stream 204 '' $requestOrigin
          continue
        }
        if ($identityCancel -and $http.method -eq 'POST') {
          Send-GSCodeCheckResponse $stream 200 '{}' $requestOrigin
          return
        }
        if ($identityRoute -and $http.method -eq 'POST') {
          try {
            if (-not $http.headers.ContainsKey('content-length')) { throw 'Missing body' }
            $length = [int]$http.headers['content-length']
            $content = New-Object byte[] $length
            $offset = 0; $stream.ReadTimeout = 1000; $readTimer = [Diagnostics.Stopwatch]::StartNew()
            while ($offset -lt $length) {
              if ($readTimer.Elapsed.TotalSeconds -gt 2) { throw 'Slow body' }
              $read = $stream.Read($content, $offset, $length - $offset)
              if ($read -le 0) { throw 'Incomplete body' }
              $offset += $read
            }
            $form = [Text.Encoding]::ASCII.GetString($content)
            if ($form -cnotmatch '^ticket=([A-Za-z0-9_-]+\.[A-Za-z0-9_-]{43})$' -or $Matches[1].Length -gt 512) { throw 'Invalid body' }
            $identity = Receive-GSCodeLauncherGitIdentity $listener $connection $IdentityRoot $Matches[1] $Request $verifier $requestOrigin
            if ($null -eq $identity) { return }
            Set-GSCodeLauncherGitIdentity $IdentityRoot $identity
            Send-GSCodeCheckResponse $stream 200 ('{"requestId":"' + $Request.requestId + '","connected":true}') $requestOrigin
          } catch {
            try { Disable-GSCodeLauncherGitIdentity $IdentityRoot } catch { }
            try { Send-GSCodeCheckResponse $stream 400 '{"connected":false}' $requestOrigin } catch { }
          }
          return
        }
        if ($StatusPath -and $http.method -eq 'POST' -and $http.path -ceq ($path + '/cancel') -and -not $alreadyRunning) {
          Stop-GSCodePlanningProcess $StatusPath $ownedProcess
          Send-GSCodeCheckResponse $stream 200 '{}' $origin
          continue
        }
        if ($http.method -ne 'GET' -or ($http.path -cne $path -and -not $identityRoute)) { Send-GSCodeCheckResponse $stream 403 '{}'; continue }
        if ($identityRoute) {
          $result = @{ requestId = $Request.requestId; client = $Request.client; report = $Report }
          if ($identityOrigin -and $requestOrigin -ceq $identityOrigin) {
            $identityRequested = $true
            $result.identityConnection = @{ challenge = $challenge }
          }
          Send-GSCodeCheckResponse $stream 200 ($result | ConvertTo-Json -Depth 5 -Compress) $requestOrigin
          if (-not $identityRequested) { return }
          continue
        }
        $lastContact = $timer.Elapsed.TotalSeconds
        $contacted = $true
        if ($StatusPath) {
          # 고정 세션 경로에서 허용된 상태만 전달한다. 오류 원문·경로·토큰은 내보내지 않는다.
          $status = if ($alreadyRunning) { [pscustomobject]@{ state = 'busy'; updatedAt = [DateTime]::UtcNow.ToString('o') } } else { Get-Content -LiteralPath $StatusPath -Raw -Encoding UTF8 | ConvertFrom-Json }
          if ($status.state -notin @('preparing', 'plugins', 'checking', 'connecting', 'opening', 'requested', 'failed', 'startFailed', 'busy', 'cancelled')) { throw 'Unknown progress state' }
          $body = @{ requestId = $Request.requestId; client = $Request.client; state = $status.state; updatedAt = $status.updatedAt } | ConvertTo-Json -Compress
        }
        Send-GSCodeCheckResponse $stream 200 $body $requestOrigin
        if (-not $StatusPath -or $alreadyRunning -or $status.state -in @('requested', 'failed', 'startFailed', 'cancelled')) { return }
      } catch { continue } finally { $connection.Dispose() }
    }
  } finally {
    $listener.Stop()
    if ($StatusPath -and (Get-Variable ownedProcess -ErrorAction SilentlyContinue) -and $ownedProcess) { Stop-GSCodePlanningProcess $StatusPath $ownedProcess }
  }
}

Export-ModuleMember -Function Get-GSCodeCheckStatus, Test-GSCodeCheckCommand, Get-GSCodeCheckWslStatus, Get-GSCodeCheckReport, Test-GSCodeReadinessOrigin, Invoke-GSCodeCheckServer
