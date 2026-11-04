$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Readiness.psm1') -Force
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
function Equal($Expected, $Actual) { if ($Expected -ne $Actual) { throw "Expected $Expected; received $Actual" } }
function Reject([scriptblock]$Action) { $rejected=$false; try { & $Action } catch { $rejected=$true }; Equal $true $rejected }
Equal 'detected' (Get-GSCodeCheckStatus { $true })
Equal 'notDetected' (Get-GSCodeCheckStatus { $false })
Equal 'unknown' (Get-GSCodeCheckStatus { throw 'access denied' })
$id = [Guid]::NewGuid().ToString('D')
$uri = 'gscode://check?requestId=' + $id + '&client=claude&port=55001'
Equal 55001 (Read-GSCodeRequest $uri).port
foreach ($bad in @(($uri + '&command=calc'), ($uri + '&returnUrl=https%3A%2F%2Fevil.example'), ($uri + '&port=55002'), ($uri.Replace('55001','80')), ($uri.Replace('55001','65536')), ($uri.Replace($id,'bad')), ($uri.Replace('claude','other')))) { Reject { Read-GSCodeRequest $bad } }
$fixture = Join-Path $env:TEMP ('gscode-readiness-http-' + [Guid]::NewGuid().ToString('N'))
$windows = Join-Path $fixture 'windows'
$null = New-Item -ItemType Directory -Path $windows
foreach ($name in @('Open-Uri.ps1','GSCode.Launcher.psm1','GSCode.Readiness.psm1','GSCode.Wsl.psm1')) { Copy-Item -LiteralPath (Join-Path $PSScriptRoot ('../windows/'+$name)) -Destination $windows }
@{ portalUrl='https://portal.example.com'; mcpUrl='https://api.example.com/mcp'; gitlabUrl='https://gitlab.example.com' } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $fixture 'bundle.json') -Encoding UTF8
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
$entry=Join-Path $windows 'Open-Uri.ps1'
@'
param([string]$SessionFile)
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
$status=[IO.Path]::ChangeExtension($SessionFile,'status.json')
Write-GSCodeJson $status @{state='connecting';updatedAt=[DateTime]::UtcNow.ToString('o')}
Start-Sleep -Seconds 120
'@ | Set-Content -LiteralPath (Join-Path $windows 'Run-Codex.ps1') -Encoding UTF8
Copy-Item -LiteralPath (Join-Path $windows 'Run-Codex.ps1') -Destination (Join-Path $windows 'Run-Claude.ps1')
foreach ($clientName in @('codex', 'claude')) {
foreach ($mode in @('cancel', 'disconnect')) {
  $id=[Guid]::NewGuid().ToString('D')
  $port=Free-Port
  $planUri='gscode://plan?requestId='+$id+'&idea=test&progressPort='+$port+'&client='+$clientName
  $key=$id + $(if ($clientName -eq 'claude') { '-claude' } else { '' })
  $process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$entry+'"'),$planUri)
  $null=$process.Handle
  $child=$null; $other=$null
  try {
    Wait-Listener $process $port
    $request="GET /check/$id HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://portal.example.com`r`n`r`n"
    $response=Http-Request $port $request
    Equal $true $response.StartsWith('HTTP/1.1 200')
    $record=Get-Content -LiteralPath (Join-Path $fixture "sessions/$key.process.json") -Raw | ConvertFrom-Json
    $child=Get-Process -Id $record.processId
    $null=$child.Handle
    & (Get-Module GSCode.Readiness) {
      param($StatusPath, $PidValue)
      Stop-GSCodePlanningProcess $StatusPath ([pscustomobject]@{ processId=$PidValue; startedAt='different-execution' })
    } (Join-Path $fixture "sessions/$key.status.json") $record.processId
    Equal $false $child.HasExited
    $otherClient=if ($clientName -eq 'claude') { 'codex' } else { 'claude' }
    $otherKey=$id + $(if ($otherClient -eq 'claude') { '-claude' } else { '' })
    Equal $true (Start-GSCodeSession $fixture ([pscustomobject]@{client=$otherClient;workspace=$fixture;prompt='isolated worker'}) $id)
    $otherRecord=Get-Content -Raw (Join-Path $fixture "sessions/$otherKey.process.json") | ConvertFrom-Json
    $other=Get-Process -Id $otherRecord.processId
    $null=$other.Handle
    if ($mode -eq 'cancel') {
      $bad=Http-Request $port "POST /check/$id/cancel HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://evil.example`r`nContent-Length: 0`r`n`r`n"
      Equal $true $bad.StartsWith('HTTP/1.1 403')
      Equal $false $child.HasExited
      $cancel=Http-Request $port "POST /check/$id/cancel HTTP/1.1`r`nHost: 127.0.0.1:$port`r`nOrigin: https://portal.example.com`r`nContent-Length: 0`r`n`r`n"
      if (-not $cancel.StartsWith('HTTP/1.1 200')) { throw ('Cancel response: ' + $cancel) }
    }
    Equal $true $child.WaitForExit(35000)
    Start-Sleep -Milliseconds 150
    $status=Get-Content -LiteralPath (Join-Path $fixture "sessions/$key.status.json") -Raw | ConvertFrom-Json
    Equal 'cancelled' $status.state
    Equal $false $other.HasExited
    Write-Host "PASS owned process cleanup: $clientName / $mode"
  } finally {
    if ($other) { if (-not $other.HasExited) { $other.Kill() }; $other.Dispose() }
    if ($child) { if (-not $child.HasExited) { $child.Kill() }; $child.Dispose() }
    if (-not $process.HasExited) { $process.Kill() }
    $process.Dispose()
  }
}
}
