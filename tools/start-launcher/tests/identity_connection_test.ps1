$ErrorActionPreference = 'Stop'
$fixture = Join-Path $env:TEMP ('gscode-identity-http-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixture
Copy-Item -LiteralPath (Join-Path $PSScriptRoot '../windows') -Destination (Join-Path $fixture 'windows') -Recurse
$utf8 = [Text.UTF8Encoding]::new($true)
$origin = 'http://localhost:5173'
[IO.File]::WriteAllText((Join-Path $fixture 'bundle.json'), (@{ portalUrl=$origin; mcpUrl='https://portal.example.test/mcp'; gitlabUrl='https://git.example.test' } | ConvertTo-Json), $utf8)
# 외부 API만 대체하고 실제 소켓·HTTP·도우미의 검증값 교환·파일 쓰기는 유지한다.
[IO.File]::AppendAllText((Join-Path $fixture 'windows/GSCode.Launcher.psm1'), @'

function Invoke-WebRequest {
  param($Uri, $Method, $Body, $ContentType, [switch]$UseBasicParsing, $MaximumRedirection, $TimeoutSec)
  if ($Uri -ne 'https://portal.example.test/api/v1/plugins/gscode/launcher-identity' -or $Method -ne 'Post' -or $MaximumRedirection -ne 0 -or $Body.Keys.Count -ne 3) { throw 'Unsafe identity exchange' }
  $sha = [Security.Cryptography.SHA256]::Create()
  try { $challenge = [Convert]::ToBase64String($sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($Body.verifier))).TrimEnd('=').Replace('+','-').Replace('/','_') } finally { $sha.Dispose() }
  if ($Body.ticket.Split('.')[0] -cne $challenge -or $Body.requestId -ne $env:GSCODE_IDENTITY_TEST_REQUEST) { throw 'Wrong request proof' }
  if ($env:GSCODE_IDENTITY_TEST_MODE -in @('cancel-after-post','abort-post')) {
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot '../exchange-started'), 'started')
    Start-Sleep -Milliseconds 1500
  }
  [pscustomobject]@{StatusCode=200;Content='{"data":{"name":"테스트 직원","email":"employee@example.test"}}'}
}
'@, $utf8)
$worker = Join-Path $fixture 'worker.ps1'
[IO.File]::WriteAllText($worker, @'
param([int]$Port,[string]$Id,[string]$Mode)
$ErrorActionPreference='Stop'
$env:GSCODE_IDENTITY_TEST_REQUEST=$Id
$env:GSCODE_IDENTITY_TEST_MODE=$Mode
Import-Module (Join-Path $PSScriptRoot 'windows/GSCode.Readiness.psm1') -Force
Invoke-GSCodeCheckServer '' ([pscustomobject]@{requestId=$Id;client='codex';port=$Port}) @{schemaVersion=2;checkedAt=[DateTime]::UtcNow.ToString('o');tools=@{git='detected'}} -InstallationCheck -IdentityRoot $PSScriptRoot -TimeoutSeconds 15
'@, $utf8)
function Equal($Expected,$Actual) { if ($Expected -cne $Actual) { throw "Expected [$Expected], got [$Actual]" } }
function Http([int]$Port,[string]$Method,[string]$Path,[string]$Origin,[string]$Body='',[string]$Extra='') {
  $client=New-Object Net.Sockets.TcpClient
  try {
    $client.Connect('127.0.0.1',$Port)
    $stream=$client.GetStream(); $stream.ReadTimeout=5000
    $headers="$Method $Path HTTP/1.1`r`nHost: 127.0.0.1:$Port`r`nOrigin: $Origin`r`n$Extra"
    if ($Body) { $headers+="Content-Type: application/x-www-form-urlencoded;charset=UTF-8`r`nContent-Length: $($Body.Length)`r`n" }
    $bytes=[Text.Encoding]::ASCII.GetBytes($headers+"`r`n"+$Body)
    $stream.Write($bytes,0,$bytes.Length)
    $reader=New-Object IO.StreamReader($stream,[Text.Encoding]::UTF8)
    return $reader.ReadToEnd()
  } finally { $client.Dispose() }
}
function Start-Check([string]$Mode = '') {
  $probe=New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback,0)
  $probe.Start(); $port=$probe.LocalEndpoint.Port; $probe.Stop()
  $id=[Guid]::NewGuid().ToString('D')
  $process=Start-Process powershell.exe -WindowStyle Hidden -PassThru -ArgumentList @('-NoProfile','-File',('"'+$worker+'"'),$port,$id,$Mode) -RedirectStandardError (Join-Path $fixture ($id+'.err'))
  $null=$process.Handle
  for ($i=0;$i -lt 80;$i++) {
    if ($process.HasExited) { throw 'Listener exited early' }
    $client=New-Object Net.Sockets.TcpClient
    try { $client.Connect('127.0.0.1',$port); return @{process=$process;port=$port;id=$id;path=('/check/'+$id+'/identity')} } catch { Start-Sleep -Milliseconds 100 } finally { $client.Dispose() }
  }
  throw 'Listener startup timed out'
}
$identityPath=Join-Path $fixture 'git-identity.json'
foreach ($mode in @('success','bad-proof','duplicate','cancel','other-origin','legacy','cancel-after-post','abort-post')) {
  $marker=Join-Path $fixture 'exchange-started'
  if (Test-Path -LiteralPath $marker) { [IO.File]::Delete($marker) }
  $check=Start-Check $mode
  try {
    $before=if (Test-Path -LiteralPath $identityPath) { (Get-FileHash -LiteralPath $identityPath).Hash } else { '' }
    if ($mode -eq 'legacy') {
      Equal $true (Http $check.port 'GET' ('/check/'+$check.id) $origin).StartsWith('HTTP/1.1 200')
    } elseif ($mode -eq 'other-origin') {
      $response=Http $check.port 'GET' $check.path 'http://localhost:5174'
      Equal $true $response.StartsWith('HTTP/1.1 200')
      Equal $false $response.Contains('challenge')
    } else {
      $response=Http $check.port 'GET' $check.path $origin
      Equal $true $response.StartsWith('HTTP/1.1 200')
      $data=($response -split "`r`n`r`n",2)[1] | ConvertFrom-Json
      Equal 43 $data.identityConnection.challenge.Length
      Equal $false $response.Contains('verifier')
      $ticket=$data.identityConnection.challenge+'.'+('a'*43)
      if ($mode -eq 'success') {
        Equal $true (Http $check.port 'POST' $check.path 'http://localhost:5174').StartsWith('HTTP/1.1 403')
        Equal $true (Http $check.port 'POST' $check.path $origin '' "Content-Length: 5000`r`n").StartsWith('HTTP/1.1 400')
        $response=Http $check.port 'POST' $check.path $origin ('ticket='+$ticket)
        Equal $true $response.StartsWith('HTTP/1.1 200')
        Equal $true $response.Contains('"connected":true')
        $identity=Get-Content -LiteralPath $identityPath -Raw -Encoding UTF8 | ConvertFrom-Json
        Equal 'employee@example.test' $identity.email
        Equal $false ([IO.File]::ReadAllText($identityPath).Contains($ticket))
      } elseif ($mode -eq 'cancel') {
        Equal $true (Http $check.port 'POST' ($check.path+'/cancel') $origin).StartsWith('HTTP/1.1 200')
      } elseif ($mode -in @('cancel-after-post','abort-post')) {
        $pending=New-Object Net.Sockets.TcpClient
        try {
          $pending.Connect('127.0.0.1',$check.port)
          $body='ticket='+$ticket
          $request="POST $($check.path) HTTP/1.1`r`nHost: 127.0.0.1:$($check.port)`r`nOrigin: $origin`r`nContent-Type: application/x-www-form-urlencoded;charset=UTF-8`r`nContent-Length: $($body.Length)`r`n`r`n$body"
          $bytes=[Text.Encoding]::ASCII.GetBytes($request)
          $pending.GetStream().Write($bytes,0,$bytes.Length)
          for ($i=0; $i -lt 60 -and -not (Test-Path -LiteralPath $marker); $i++) { Start-Sleep -Milliseconds 50 }
          Equal $true (Test-Path -LiteralPath $marker)
          if ($mode -eq 'cancel-after-post') { Equal $true (Http $check.port 'POST' ($check.path+'/cancel') $origin).StartsWith('HTTP/1.1 200') }
        } finally { $pending.Dispose() }
      } else {
        $body=if ($mode -eq 'duplicate') { 'ticket='+$ticket+'&ticket='+$ticket } else { 'ticket='+('x'*43)+'.'+('a'*43) }
        Equal $true (Http $check.port 'POST' $check.path $origin $body).StartsWith('HTTP/1.1 400')
      }
    }
    Equal $true $check.process.WaitForExit(4000)
    Equal 0 $check.process.ExitCode
    if ($mode -in @('bad-proof','duplicate')) {
      $identity=Get-Content -LiteralPath $identityPath -Raw -Encoding UTF8 | ConvertFrom-Json
      Equal 'employee@example.test' $identity.email
      Equal $false $identity.connected
    } elseif ($mode -ne 'success') { Equal $before (Get-FileHash -LiteralPath $identityPath).Hash }
    Write-Host ('PASS 실제 로컬 사용자 연결: '+$mode)
  } finally { if (-not $check.process.HasExited) { $check.process.Kill() }; $check.process.Dispose() }
}
Write-Host ('Identity HTTP fixtures: '+$fixture)
