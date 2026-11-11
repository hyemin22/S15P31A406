$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Readiness.psm1') -Force
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
function Equal($Expected, $Actual) { if ($Expected -ne $Actual) { throw "Expected $Expected; received $Actual" } }
function Reject([scriptblock]$Action) { $rejected=$false; try { & $Action } catch { $rejected=$true }; Equal $true $rejected }
Equal 'detected' (Get-GSCodeCheckStatus { $true })
Equal 'notDetected' (Get-GSCodeCheckStatus { $false })
Equal 'unknown' (Get-GSCodeCheckStatus { throw 'access denied' })
$readiness = Get-Module GSCode.Readiness
foreach ($case in @(@('ready','detected'),@('notReady','notDetected'),@('unsupported','notDetected'),@('unknown','unknown'))) {
  & $readiness { param($State) $script:wslState=$State; function script:Get-GSCodeWslState { return [pscustomobject]@{state=$script:wslState} } } $case[0]
  Equal $case[1] (Get-GSCodeCheckWslStatus)
}
& $readiness { function script:Get-GSCodeWslState { throw 'read-only probe failed' } }
Equal 'unknown' (Get-GSCodeCheckWslStatus)
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Readiness.psm1') -Force
Write-Host 'PASS WSL 준비·미준비·미지원·조회 실패 상태를 구분'
foreach ($origin in @('https://gscode.co.kr', 'http://localhost:5173', 'https://localhost:5174', 'https://gscode.localhost:5173', 'http://gscode.localhost:5173', 'http://127.0.0.1:3000', 'https://[::1]:4443')) { Equal $true (Test-GSCodeReadinessOrigin $origin) }
foreach ($origin in @('', 'null', 'https://evil.example', 'http://gscode.co.kr', 'https://gscode.co.kr:444', 'https://sub.gscode.co.kr', 'http://localhost.evil.example', 'https://gscode.localhost.evil.example', 'https://evil.gscode.localhost', 'https://gscode.localhost/path', 'http://127.0.0.2:3000', 'http://localhost/path', 'http://localhost/', 'http://user@localhost', 'http://localhost?x=1', 'http://localhost#x', 'ftp://localhost', 'http://127.1:3000')) { Equal $false (Test-GSCodeReadinessOrigin $origin) }
Reject { Invoke-GSCodeCheckServer '' ([pscustomobject]@{}) @{} -InstallationCheck -StatusPath 'unused' }
Reject { Invoke-GSCodeCheckServer '' ([pscustomobject]@{}) @{} -InstallationCheck -OnStart {} }
$id = [Guid]::NewGuid().ToString('D')
$uri = 'gscode://check?requestId=' + $id + '&client=claude&port=55001'
Equal 55001 (Read-GSCodeRequest $uri).port
Equal 48731 (Read-GSCodeRequest ($uri.Replace('55001','48731'))).port
foreach ($badPort in @('48730','48732','49151')) { Reject { Read-GSCodeRequest ($uri.Replace('55001',$badPort)) } }
foreach ($bad in @(($uri + '&command=calc'), ($uri + '&returnUrl=https%3A%2F%2Fevil.example'), ($uri + '&port=55002'), ($uri.Replace('55001','80')), ($uri.Replace('55001','65536')), ($uri.Replace($id,'bad')), ($uri.Replace('claude','other')))) { Reject { Read-GSCodeRequest $bad } }
$fixture = Join-Path $env:TEMP ('gscode-readiness-http-' + [Guid]::NewGuid().ToString('N'))
$windows = Join-Path $fixture 'windows'
$null = New-Item -ItemType Directory -Path $windows
foreach ($name in @('Open-Uri.ps1','GSCode.Launcher.psm1','GSCode.Readiness.psm1','GSCode.Wsl.psm1','GSCode.Apps.psm1')) { Copy-Item -LiteralPath (Join-Path $PSScriptRoot ('../windows/'+$name)) -Destination $windows }
@{ portalUrl='https://gscode.co.kr:443/'; mcpUrl='https://api.example.com/mcp'; gitlabUrl='https://gitlab.example.com' } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $fixture 'bundle.json') -Encoding UTF8
function Free-Port {
  $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback,0)
  $listener.Start()
  try { $port=$listener.LocalEndpoint.Port } finally { $listener.Stop() }
  if ($port -lt 49152) { throw 'Expected ephemeral port' }
  return $port
}
function Wait-Listener($Process, [int]$Port) {
  for ($i=0; $i -lt 80; $i++) {
    if ($Process.HasExited) { throw 'Listener exited before startup' }
    $probe=New-Object Net.Sockets.TcpClient
    try { $probe.Connect('127.0.0.1',$Port); return } catch { Start-Sleep -Milliseconds 100 } finally { $probe.Dispose() }
  }
  throw 'Listener did not start'
}
function Http-Request([int]$Port,[string]$Request) {
  $client=New-Object Net.Sockets.TcpClient
  try {
    $client.Connect('127.0.0.1',$Port)
    $stream=$client.GetStream(); $stream.ReadTimeout=3000
    $bytes=[Text.Encoding]::ASCII.GetBytes($Request)
    $stream.Write($bytes,0,$bytes.Length)
    $reader=New-Object IO.StreamReader($stream,[Text.Encoding]::UTF8)
    return $reader.ReadToEnd()
  } finally { $client.Dispose() }
}
$port=Free-Port
$occupied = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $port)
$occupied.Server.ExclusiveAddressUse = $true
$occupied.Start()
try {
  $script:unexpectedStart = $false
  $message = ''
  try { Invoke-GSCodeCheckServer 'https://gscode.co.kr:443/' ([pscustomobject]@{ requestId=$id; client='codex'; port=$port }) $null -OnStart { $script:unexpectedStart = $true } } catch { $message = $_.Exception.Message }
  Equal $true $message.StartsWith('이전 확인 작업이 실행 중이거나')
  Equal $false $script:unexpectedStart
  Write-Host 'PASS 포트 충돌은 사용자 안내로 변환하고 작업을 실행하지 않음'
} finally { $occupied.Stop() }
$launchUri='gscode://check?requestId='+$id+'&client=claude&port='+$port
$entry=Join-Path $windows 'Open-Uri.ps1'
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$entry+'"'),$launchUri) -RedirectStandardError (Join-Path $fixture 'stderr.log')
$null = $process.Handle
try {
  Wait-Listener $process $port
  $path='/check/'+$id
  $hostLine="Host: 127.0.0.1:$port"
  $originLine='Origin: https://gscode.co.kr'
  foreach ($bad in @(
    "GET $path HTTP/1.1`r`n$hostLine`r`nOrigin: https://evil.example`r`n`r`n",
    "GET $path HTTP/1.1`r`n$hostLine`r`nOrigin: https://gscode.co.kr.evil.example`r`n`r`n",
    "GET $path HTTP/1.1`r`n$hostLine`r`nOrigin: http://gscode.co.kr`r`n`r`n",
    "GET $path HTTP/1.1`r`n$hostLine`r`nOrigin: https://gscode.co.kr:444`r`n`r`n",
    "GET /check/wrong HTTP/1.1`r`n$hostLine`r`n$originLine`r`n`r`n",
    "GET $path HTTP/1.1`r`nHost: evil.example`r`n$originLine`r`n`r`n",
    "GET $path HTTP/1.1`r`n$hostLine`r`n`r`n"
  )) {
    $response=Http-Request $port $bad
    Equal $true $response.StartsWith('HTTP/1.1 403')
    Equal $false $response.Contains('Access-Control-Allow-Origin:')
    Equal $false $response.Contains('checkedAt')
  }
  $response=Http-Request $port "GET $path HTTP/1.1`r`n$hostLine`r`n$originLine`r`n$originLine`r`n`r`n"
  Equal $true $response.StartsWith('HTTP/1.1 400')
  $response=Http-Request $port "GET $path HTTP/1.1`r`n$hostLine`r`n$originLine`r`nContent-Length: 10`r`n`r`n"
  Equal $true $response.StartsWith('HTTP/1.1 400')
  $response=Http-Request $port "OPTIONS $path HTTP/1.1`r`n$hostLine`r`n$originLine`r`nAccess-Control-Request-Method: POST`r`n`r`n"
  Equal $true $response.StartsWith('HTTP/1.1 403')
  $response=Http-Request $port "OPTIONS $path HTTP/1.1`r`n$hostLine`r`n$originLine`r`nAccess-Control-Request-Method: GET`r`nAccess-Control-Request-Headers: cache-control, pragma`r`nAccess-Control-Request-Private-Network: true`r`n`r`n"
  Equal $true $response.StartsWith('HTTP/1.1 204')
  Equal $true $response.Contains('Access-Control-Allow-Origin: https://gscode.co.kr')
  Equal $true $response.Contains('Vary: Origin')
  Equal $true $response.Contains('Access-Control-Allow-Headers: Cache-Control, Pragma')
  Equal $true $response.Contains('Access-Control-Allow-Private-Network: true')
  $response=Http-Request $port "GET $path HTTP/1.1`r`n$hostLine`r`n$originLine`r`n`r`n"
  Equal $true $response.StartsWith('HTTP/1.1 200')
  $body=($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json
  Equal $id $body.requestId
  Equal 'claude' $body.client
  Equal 5 @($body.report.tools.PSObject.Properties).Count
  Equal 2 $body.report.schemaVersion
  Equal 'claudeDesktop,codexDesktop,docker,git,wsl' ((@($body.report.tools.PSObject.Properties.Name) | Sort-Object) -join ',')
  Equal $true ($body.report.tools.wsl -in @('detected','notDetected','unknown'))
  Equal $true $body.report.supportsPlanProgress
  Equal $true $process.WaitForExit(35000)
  Equal 0 $process.ExitCode
  Equal $false (Test-Path -LiteralPath (Join-Path $fixture 'sessions'))
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }

# 설치 출처와 무관하며 bundle.json이 없어도 읽기 전용 확인은 가능하다.
$bundlePath = Join-Path $fixture 'bundle.json'
$bundleText = [IO.File]::ReadAllText($bundlePath)
[IO.File]::Delete($bundlePath)
foreach ($origin in @('http://localhost:5173', 'https://localhost:5174', 'https://gscode.localhost:5173', 'http://gscode.localhost:5173', 'http://127.0.0.1:3000', 'https://[::1]:4443')) {
  $port=Free-Port
  $launchUri='gscode://check?requestId='+$id+'&client=codex&port='+$port
  $process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$entry+'"'),$launchUri)
  $null=$process.Handle
  try {
    Wait-Listener $process $port
    $request="OPTIONS /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: $origin`r`nAccess-Control-Request-Method: GET`r`n`r`n"
    Equal $true (Http-Request $port $request).Contains(('Access-Control-Allow-Origin: ' + $origin))
    $request="GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: $origin`r`n`r`n"
    $response=Http-Request $port $request
    Equal $true $response.StartsWith('HTTP/1.1 200')
    Equal $true $response.Contains(('Access-Control-Allow-Origin: ' + $origin))
    Equal $true $process.WaitForExit(4000)
    Equal 0 $process.ExitCode
  } finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }
}
[IO.File]::WriteAllText($bundlePath,$bundleText,[Text.UTF8Encoding]::new($false))
Write-Host 'PASS 공통 운영·localhost 정책, 실제 CORS 응답과 설치 설정 없는 조회'

$worker=Join-Path $fixture 'timeout.ps1'
Equal 55001 (Read-GSCodeRequest ('gscode://plan?requestId='+$id+'&idea=test&progressPort=55001')).progressPort
Equal 48731 (Read-GSCodeRequest ('gscode://plan?requestId='+$id+'&idea=test&progressPort=48731')).progressPort
foreach ($badPort in @('48730','48732','49151','65536')) { Reject { Read-GSCodeRequest ('gscode://plan?requestId='+$id+'&idea=test&progressPort='+$badPort) } }
Reject { Read-GSCodeRequest ('gscode://plan?requestId='+$id+'&idea=test&progressPort=80') }
$progressWorker=Join-Path $fixture 'progress.ps1'
@'
param([int]$Port,[string]$Id)
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Launcher.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Readiness.psm1') -Force
$statusPath=Join-Path $PSScriptRoot 'progress.status.json'
Invoke-GSCodeCheckServer 'https://gscode.co.kr:443/' ([pscustomobject]@{requestId=$Id;client='claude';port=$Port}) $null -TimeoutSeconds 20 -StatusPath $statusPath -OnStart {
  Write-GSCodeJson $statusPath @{state='plugins';updatedAt=[DateTime]::UtcNow.ToString('o');message='private-token-do-not-send'}
}
'@ | Set-Content -LiteralPath $progressWorker -Encoding UTF8
$port=Free-Port
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$progressWorker+'"'),$port,$id)
$null=$process.Handle
try {
  Wait-Listener $process $port
  # 설치 확인의 localhost 허용을 기획 실행·취소 권한으로 확대하지 않는다.
  $denied="GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: http://localhost:5173`r`n`r`n"
  Equal $true (Http-Request $port $denied).StartsWith('HTTP/1.1 403')
  $request="GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://gscode.co.kr`r`n`r`n"
  $response=Http-Request $port $request
  Equal $true $response.StartsWith('HTTP/1.1 200')
  Equal $false $response.Contains('private-token')
  Equal 'plugins' (($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json).state
  Equal $false $process.HasExited
  foreach ($state in @('connecting','requested')) {
    Write-GSCodeJson (Join-Path $fixture 'progress.status.json') @{state=$state;updatedAt=[DateTime]::UtcNow.ToString('o')}
    $response=Http-Request $port $request
    Equal $state (($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json).state
  }
  Equal $true $process.WaitForExit(4000)
  Equal 0 $process.ExitCode
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }

@'
param([int]$Port,[string]$Id)
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Readiness.psm1') -Force
Invoke-GSCodeCheckServer 'https://gscode.co.kr:443/' ([pscustomobject]@{requestId=$Id;client='codex';port=$Port}) @{} -TimeoutSeconds 2
'@ | Set-Content -LiteralPath $worker -Encoding UTF8
$port=Free-Port
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$worker+'"'),$port,$id)
$null = $process.Handle
try {
  Wait-Listener $process $port
  Equal $true $process.WaitForExit(5000)
  Equal 0 $process.ExitCode
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }
Write-Host 'Readiness probes, URI boundaries, actual HTTP/CORS, one-shot completion and expiry passed.'

# 실제 plan URI 진입점을 통과한다. 앱 실행 작업만 대체하여 브라우저 상태 연결을 검증한다.
@'
param([string]$SessionFile)
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
$status=[IO.Path]::ChangeExtension($SessionFile,'status.json')
Write-GSCodeJson $status @{state='connecting';updatedAt=[DateTime]::UtcNow.ToString('o')}
Start-Sleep -Milliseconds 1500
Write-GSCodeJson $status @{state='requested';updatedAt=[DateTime]::UtcNow.ToString('o')}
'@ | Set-Content -LiteralPath (Join-Path $windows 'Run-Codex.ps1') -Encoding UTF8
$port=48731
$planUri='gscode://plan?requestId='+$id+'&idea=test&progressPort='+$port
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$entry+'"'),$planUri)
$null=$process.Handle
try {
  Wait-Listener $process $port
  $request="GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://gscode.co.kr`r`n`r`n"
  $states=@()
  for($i=0;$i -lt 20;$i++) {
    $response=Http-Request $port $request
    $result=($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json
    $states+=$result.state
    Equal 'codex' $result.client
    if($result.state -eq 'requested'){break}
    Start-Sleep -Milliseconds 150
  }
  Equal $true ($states -contains 'connecting')
  Equal 'requested' $states[-1]
  Equal $true $process.WaitForExit(4000)
  Equal 0 $process.ExitCode
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }
$reusedListener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $port)
$reusedListener.Server.ExclusiveAddressUse = $true
try { $reusedListener.Start() } finally { $reusedListener.Stop() }
Write-Host 'PASS 고정 포트로 기획을 실행하고 완료 응답 직후 같은 포트를 재사용'
Write-Host 'Plan URI -> session worker -> browser progress passed (app launch stubbed).'

@'
param([int]$Port,[string]$Id)
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Readiness.psm1') -Force
Invoke-GSCodeCheckServer 'https://gscode.co.kr:443/' ([pscustomobject]@{requestId=$Id;client='codex';port=$Port}) $null -StatusPath (Join-Path $PSScriptRoot 'missing-status.json') -OnStart { $false }
'@ | Set-Content -LiteralPath $worker -Encoding UTF8
$port=Free-Port
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$worker+'"'),$port,$id)
$null=$process.Handle
try {
  Wait-Listener $process $port
  $response=Http-Request $port "GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://gscode.co.kr`r`n`r`n"
  $result=($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json
  Equal 'busy' $result.state
  Equal $true $process.WaitForExit(35000)
  Equal 0 $process.ExitCode
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }
Write-Host 'PASS duplicate worker returns busy and closes listener'

# 시작 실패의 원인은 로컬에 남기고 브라우저에는 고정 상태만 보낸다.
@'
param([int]$Port,[string]$Id)
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Launcher.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Readiness.psm1') -Force
Invoke-GSCodeCheckServer 'https://gscode.co.kr:443/' ([pscustomobject]@{requestId=$Id;client='codex';port=$Port}) $null -StatusPath (Join-Path $PSScriptRoot 'start-failed.json') -OnStart { throw 'private-startup-cause-do-not-send' }
'@ | Set-Content -LiteralPath $worker -Encoding UTF8
$port=Free-Port
$process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$worker+'"'),$port,$id)
$null=$process.Handle
try {
  Wait-Listener $process $port
  $response=Http-Request $port "GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://gscode.co.kr`r`n`r`n"
  $result=($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json
  Equal 'startFailed' $result.state
  Equal $false $response.Contains('private-startup-cause')
  Equal 'private-startup-cause-do-not-send' (Get-Content -LiteralPath (Join-Path $fixture 'start-failed.json') -Raw | ConvertFrom-Json).message
  Equal $true $process.WaitForExit(35000)
  Equal 0 $process.ExitCode
} finally { if (-not $process.HasExited) { $process.Kill() }; $process.Dispose() }
Write-Host 'PASS startup failure preserves local cause and returns only startFailed'
