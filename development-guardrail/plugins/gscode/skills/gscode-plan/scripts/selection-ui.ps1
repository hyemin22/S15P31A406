param(
  [ValidateSet('Start', 'Status', 'Wait', 'Cancel', 'Serve')][string]$Action = 'Start',
  [ValidatePattern('^[a-z][a-z0-9_-]{0,63}$')][string]$QuestionId = 'features',
  [string]$Selected = '',
  [string]$OptionsPath = '',
  [string]$QuestionPath = '',
  [string]$Custom = '',
  [string]$SessionId = '',
  [string]$SessionRoot = '',
  [ValidateRange(1, 40)][int]$TimeoutSeconds = 20,
  [ValidateRange(30, 900)][int]$LifetimeSeconds = 600
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
Set-StrictMode -Version Latest
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$utf8 = [Text.UTF8Encoding]::new($false)
if (-not $SessionRoot) { $SessionRoot = [IO.Path]::GetTempPath() }
if (-not [IO.Path]::IsPathRooted($SessionRoot)) { throw 'Selection root must be absolute.' }
$SessionRoot = [IO.Path]::GetFullPath($SessionRoot)

function Write-SelectionJson([string]$Path, $Value) {
  $bytes = $utf8.GetBytes(($Value | ConvertTo-Json -Depth 16))
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($true) {
    $stream = $null
    try {
      # Codex 작업 폴더는 쓰기가 가능해도 이름 변경·삭제 권한은 없을 수 있다.
      # 같은 파일을 배타적으로 잠근 뒤 기록해 부분 JSON을 읽지 않도록 한다.
      $stream = [IO.File]::Open($Path, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::Write, [IO.FileShare]::None)
      $stream.SetLength(0)
      $stream.Write($bytes, 0, $bytes.Length)
      $stream.Flush($true)
      return
    } catch [IO.IOException] {
      if ($timer.ElapsedMilliseconds -ge 2000) { throw }
      Start-Sleep -Milliseconds 20
    } finally { if ($null -ne $stream) { $stream.Dispose() } }
  }
}
function Get-SelectionDirectory([string]$Id) {
  if ($Id -notmatch '^[a-f0-9]{32}$') { throw 'Invalid selection session.' }
  $directory = Join-Path $SessionRoot ('gscode-selection-' + $Id)
  if ((Test-Path -LiteralPath $directory) -and ((Get-Item -LiteralPath $directory).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Linked session directory is not allowed.' }
  return $directory
}
function Read-SelectionJson([string]$Path) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($true) {
    $stream = $null
    $reader = $null
    try {
      # 배타 쓰기가 끝난 JSON만 읽고, 읽는 동안에는 쓰기를 막는다.
      $stream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
      $reader = [IO.StreamReader]::new($stream, $utf8)
      return ($reader.ReadToEnd() | ConvertFrom-Json)
    } catch [IO.IOException] {
      if ($timer.ElapsedMilliseconds -ge 2000) { throw }
      Start-Sleep -Milliseconds 20
    } finally {
      if ($null -ne $reader) { $reader.Dispose() }
      elseif ($null -ne $stream) { $stream.Dispose() }
    }
  }
}
function Read-SelectionState([string]$Directory) {
  $answerPath = Join-Path $Directory 'answer.json'
  if (Test-Path -LiteralPath $answerPath) { return (Read-SelectionJson $answerPath) }
  return (Read-SelectionJson (Join-Path $Directory 'state.json'))
}
function Send-SelectionResponse($Stream, [int]$Status, [string]$Type, [byte[]]$Body) {
  $headers = "HTTP/1.1 $Status Response`r`nContent-Type: $Type`r`nContent-Length: $($Body.Length)`r`nConnection: close`r`nCache-Control: no-store`r`nX-Content-Type-Options: nosniff`r`nReferrer-Policy: no-referrer`r`nContent-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'self'`r`n`r`n"
  $head = [Text.Encoding]::ASCII.GetBytes($headers)
  $Stream.Write($head, 0, $head.Length)
  $Stream.Write($Body, 0, $Body.Length)
  $Stream.Flush()
}
function Send-SelectionData($Stream, [int]$Status, $Value) {
  Send-SelectionResponse $Stream $Status 'application/json; charset=utf-8' ($utf8.GetBytes(($Value | ConvertTo-Json -Depth 16 -Compress)))
}

if ($Action -eq 'Start') {
  $SessionId = [Guid]::NewGuid().ToString('N')
  $directory = Get-SelectionDirectory $SessionId
  $null = [IO.Directory]::CreateDirectory($directory)
  if ($QuestionPath) {
    if ($OptionsPath) { throw 'Use either a question or feature options, not both.' }
    if (-not [IO.Path]::IsPathRooted($QuestionPath) -or -not (Test-Path -LiteralPath $QuestionPath -PathType Leaf)) { throw 'Question file must exist at an absolute path.' }
    $customQuestion = Get-Content -LiteralPath $QuestionPath -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($field in @('id', 'title', 'multiSelect', 'options')) {
      if (-not $customQuestion.PSObject.Properties[$field]) { throw 'Question must contain id, title, multiSelect, and options.' }
    }
    if ([string]$customQuestion.id -ne $QuestionId -or [string]::IsNullOrWhiteSpace([string]$customQuestion.title) -or ([string]$customQuestion.title).Length -gt 200 -or $customQuestion.multiSelect -isnot [bool]) { throw 'Invalid question identity, title, or selection mode.' }
    $questionOptions = @($customQuestion.options)
    if ($questionOptions.Count -lt 2 -or $questionOptions.Count -gt 4) { throw 'Question must contain 2 to 4 options.' }
    $seenValues = @{}
    foreach ($option in $questionOptions) {
      foreach ($field in @('label', 'value', 'description')) {
        if (-not $option.PSObject.Properties[$field] -or $option.$field -isnot [string]) { throw 'Question options must contain string label, value, and description.' }
      }
      if ([string]::IsNullOrWhiteSpace($option.label) -or $option.value -notmatch '^[a-zA-Z0-9_-]{1,64}$' -or $seenValues.ContainsKey($option.value)) { throw 'Question option values must be unique and valid.' }
      $seenValues[$option.value] = $true
    }
    $explain = ''
    if ($customQuestion.PSObject.Properties['explain']) { $explain = [string]$customQuestion.explain }
    $question = [PSCustomObject]@{ title=$customQuestion.title; explain=$explain; multiSelect=$customQuestion.multiSelect; options=$questionOptions }
  } else {
    $library = Get-Content -LiteralPath (Join-Path $PSScriptRoot '../references/selection-questions.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $matches = @($library.questions | Where-Object { $_.id -eq $QuestionId })
    if ($matches.Count -ne 1) { throw 'Question is not defined. Provide a question file.' }
    $question = $matches[0]
  }
  if ($QuestionId -eq 'features' -and -not $QuestionPath) {
    if (-not $OptionsPath) { throw 'Dynamic feature options are required.' }
    if (-not [IO.Path]::IsPathRooted($OptionsPath)) { throw 'Feature options path must be absolute.' }
    $optionsPathFull = [IO.Path]::GetFullPath($OptionsPath)
    if (-not (Test-Path -LiteralPath $optionsPathFull -PathType Leaf)) { throw 'Feature options file is missing.' }
    $parsedOptions = Get-Content -LiteralPath $optionsPathFull -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($parsedOptions.PSObject.Properties['options']) {
      $dynamicOptions = @($parsedOptions.options)
    } elseif ($parsedOptions.PSObject.Properties['features']) {
      $dynamicOptions = @($parsedOptions.features | ForEach-Object { [PSCustomObject]@{label=$_.name; value=$_.id; description=$_.description; uiType=$_.uiType} })
    } else {
      $dynamicOptions = @($parsedOptions)
    }
    if ($dynamicOptions.Count -lt 2 -or $dynamicOptions.Count -gt 4) { throw 'Feature options must contain 2 to 4 items.' }
    $seenValues = @{}
    foreach ($option in $dynamicOptions) {
      if (-not $option.PSObject.Properties['label'] -or -not $option.PSObject.Properties['value'] -or -not $option.PSObject.Properties['description'] -or -not $option.PSObject.Properties['uiType']) { throw 'Feature options must contain label, value, description, and uiType.' }
      if (-not [string]$option.value -or $seenValues.ContainsKey([string]$option.value)) { throw 'Feature option values must be unique and non-empty.' }
      if ([string]$option.uiType -notin @('form', 'list', 'detail', 'approval', 'chart', 'cards', 'table', 'other')) { throw 'Feature option uiType is invalid.' }
      $seenValues[[string]$option.value] = $true
    }
    $question.options = $dynamicOptions
  }
  $values = @($Selected.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ } | Select-Object -Unique)
  $allowed = @($question.options | ForEach-Object { $_.value })
  # An empty array emitted by an if pipeline becomes null/AutomationNull in Windows PowerShell.
  [string[]]$exclusive = @()
  if ($question.PSObject.Properties['exclusive']) { $exclusive = @($question.exclusive) }
  if (@($values | Where-Object { $_ -notin $allowed }).Count -or $Custom.Length -gt 500) { throw 'Invalid initial selection.' }
  if (-not $question.multiSelect -and $values.Count -gt 1) { throw 'Single-choice question accepts one value.' }
  if (@($values | Where-Object { $_ -in $exclusive }).Count -and ($values.Count -gt 1 -or $Custom.Trim())) { throw 'Conflicting selections.' }
  if (-not $question.multiSelect -and $values.Count -and $Custom.Trim()) { throw 'Single-choice answer is ambiguous.' }
  $request = @{
    questionId = $QuestionId; expiresAt = [DateTime]::UtcNow.AddSeconds($LifetimeSeconds).ToString('o')
    question = @{title=$question.title; explain=$question.explain; multiSelect=[bool]$question.multiSelect; options=$question.options; exclusive=$exclusive; selected=$values; custom=$Custom; allowCustom=$true}
  }
  Write-SelectionJson (Join-Path $directory 'request.json') $request
  Write-SelectionJson (Join-Path $directory 'state.json') @{state='starting'; sessionId=$SessionId; confirmed=$false}
  $scriptPath = $PSCommandPath.Replace("'", "''")
  $rootArgument = $SessionRoot.Replace("'", "''")
  $command = "& '$scriptPath' -Action Serve -SessionId '$SessionId' -SessionRoot '$rootArgument'"
  # ShellExecute separates the worker from a calling agent's inherited pipe handles.
  $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
  $process = Start-Process powershell.exe -WindowStyle Hidden -ArgumentList @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', $encoded) -PassThru
  $timer = [Diagnostics.Stopwatch]::StartNew()
  do {
    $state = Read-SelectionState $directory
    if ($state.state -ne 'starting') { break }
    if ($process.HasExited) { $process.Dispose(); throw 'Selection worker stopped before readiness.' }
    Start-Sleep -Milliseconds 100
  } while ($timer.Elapsed.TotalSeconds -lt 10)
  if ($state.state -ne 'pending') { throw 'Selection screen did not start.' }
  $process.Dispose()
  $state | ConvertTo-Json -Depth 12 -Compress
  exit
}

$directory = Get-SelectionDirectory $SessionId
if ($Action -eq 'Cancel') {
  Write-SelectionJson (Join-Path $directory 'cancel.json') @{cancelled=$true}
}
if ($Action -in @('Status', 'Wait', 'Cancel')) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  do {
    $state = Read-SelectionState $directory
    if ($Action -ne 'Wait' -or $state.state -ne 'pending') { break }
    Start-Sleep -Milliseconds 200
  } while ($timer.Elapsed.TotalSeconds -lt $TimeoutSeconds)
  $state | ConvertTo-Json -Depth 12 -Compress
  exit
}

$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$completed = $false
try {
  $request = Get-Content -LiteralPath (Join-Path $directory 'request.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  $question = $request.question
  $assetsRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../assets/selection-ui'))
  if (-not (Test-Path -LiteralPath (Join-Path $assetsRoot 'index.html'))) { throw 'Selection assets are missing.' }
  $listener.Start()
  $port = ([Net.IPEndPoint]$listener.LocalEndpoint).Port
  $origin = 'http://127.0.0.1:' + $port
  $prefix = '/' + $SessionId + '/'
  $files = @{}
  Get-ChildItem -LiteralPath $assetsRoot -File -Recurse | ForEach-Object {
    $relative = $_.FullName.Substring($assetsRoot.Length).TrimStart('\', '/').Replace('\', '/')
    $files[$prefix + $relative] = $_.FullName
  }
  $files[$prefix] = Join-Path $assetsRoot 'index.html'
  Write-SelectionJson (Join-Path $directory 'state.json') @{state='pending'; sessionId=$SessionId; sessionRoot=$SessionRoot; confirmed=$false; url=($origin + $prefix); processId=$PID; expiresAt=$request.expiresAt}
  while ([DateTime]::UtcNow -lt [DateTime]::Parse($request.expiresAt).ToUniversalTime()) {
    if (Test-Path -LiteralPath (Join-Path $directory 'cancel.json')) { break }
    if (-not $listener.Pending()) { Start-Sleep -Milliseconds 100; continue }
    $client = $listener.AcceptTcpClient()
    $stream = $null
    try {
      $client.ReceiveTimeout = 3000
      $client.SendTimeout = 3000
      $stream = $client.GetStream()
      $header = [Text.StringBuilder]::new()
      $readTimer = [Diagnostics.Stopwatch]::StartNew()
      do {
        $byte = $stream.ReadByte()
        if ($byte -lt 0 -or $header.Length -gt 8192 -or $readTimer.ElapsedMilliseconds -gt 5000) { throw 'Invalid HTTP header.' }
        $null = $header.Append([char]$byte)
      } until ($header.ToString().EndsWith("`r`n`r`n"))
      $lines = $header.ToString().Split([string[]]@("`r`n"), [StringSplitOptions]::None)
      $first = $lines[0].Split(' ')
      if ($first.Count -ne 3) { throw 'Invalid HTTP request.' }
      $headers = @{}
      foreach ($line in $lines | Select-Object -Skip 1) {
        if (-not $line) { continue }
        $pair = $line.Split([char[]]@(':'), 2)
        if ($pair.Count -ne 2 -or $headers.ContainsKey($pair[0])) { throw 'Invalid HTTP headers.' }
        $headers[$pair[0]] = $pair[1].Trim()
      }
      $target = $first[1].Split('?')[0]
      if (-not $headers.ContainsKey('Host') -or $headers.Host -cne ('127.0.0.1:' + $port) -or -not $target.StartsWith($prefix, [StringComparison]::Ordinal)) {
        Send-SelectionData $stream 404 @{error='not_found'}; continue
      }
      if ($first[0] -eq 'GET' -and $target -eq ($prefix + 'api/question')) {
        Send-SelectionData $stream 200 $question; continue
      }
      if ($first[0] -eq 'GET' -and $files.ContainsKey($target)) {
        $extension = [IO.Path]::GetExtension($files[$target])
        $mime = switch ($extension) { '.html' {'text/html; charset=utf-8'} '.js' {'text/javascript; charset=utf-8'} '.css' {'text/css; charset=utf-8'} '.woff2' {'font/woff2'} '.woff' {'font/woff'} '.txt' {'text/plain; charset=utf-8'} default {'application/octet-stream'} }
        Send-SelectionResponse $stream 200 $mime ([IO.File]::ReadAllBytes($files[$target])); continue
      }
      if ($first[0] -ne 'POST' -or $target -notin @(($prefix + 'api/answer'), ($prefix + 'api/cancel'))) {
        Send-SelectionData $stream 404 @{error='not_found'}; continue
      }
      if (-not $headers.ContainsKey('Origin') -or $headers.Origin -cne $origin) {
        Send-SelectionData $stream 403 @{error='origin_denied'}; continue
      }
      if ($headers.ContainsKey('Transfer-Encoding') -or -not $headers.ContainsKey('Content-Length') -or $headers['Content-Length'] -notmatch '^\d{1,5}$') { throw 'Invalid body length.' }
      $length = [int]$headers['Content-Length']
      if ($length -gt 16384) { Send-SelectionData $stream 413 @{error='body_too_large'}; continue }
      $body = New-Object byte[] $length
      $offset = 0
      while ($offset -lt $length) {
        $read = $stream.Read($body, $offset, $length - $offset)
        if ($read -le 0 -or $readTimer.ElapsedMilliseconds -gt 8000) { throw 'Incomplete body.' }
        $offset += $read
      }
      if ($target -eq ($prefix + 'api/cancel')) {
        Write-SelectionJson (Join-Path $directory 'state.json') @{state='cancelled'; sessionId=$SessionId; confirmed=$false}
        Send-SelectionData $stream 200 @{saved=$true}
        $completed = $true; break
      }
      $answer = $utf8.GetString($body) | ConvertFrom-Json
      if ($answer -isnot [PSCustomObject] -or -not $answer.PSObject.Properties['selected'] -or $answer.selected -isnot [Array] -or @($answer.PSObject.Properties.Name | Where-Object {$_ -notin @('selected','custom')}).Count) {
        Send-SelectionData $stream 400 @{error='invalid_answer'}; continue
      }
      $values = @($answer.selected)
      $customAnswer = if ($answer.PSObject.Properties['custom'] -and $answer.custom -is [string]) { $answer.custom } else { '' }
      $allowed = @($question.options | ForEach-Object { $_.value })
      $exclusive = @($question.exclusive)
      if (@($values | Where-Object { $_ -isnot [string] -or $_ -notin $allowed }).Count -or $values.Count -ne @($values | Select-Object -Unique).Count -or $customAnswer.Length -gt 500 -or ($values.Count -eq 0 -and -not $customAnswer.Trim())) {
        Send-SelectionData $stream 400 @{error='invalid_selection'}; continue
      }
      if ((-not $question.multiSelect -and ($values.Count -gt 1 -or ($values.Count -and $customAnswer.Trim()))) -or (@($values | Where-Object {$_ -in $exclusive}).Count -and ($values.Count -gt 1 -or $customAnswer.Trim()))) {
        Send-SelectionData $stream 400 @{error='conflicting_selection'}; continue
      }
      $ordered = @($allowed | Where-Object { $_ -in $values })
      Write-SelectionJson (Join-Path $directory 'answer.json') @{state='completed'; sessionId=$SessionId; confirmed=$true; questionId=$request.questionId; multiSelect=[bool]$question.multiSelect; selected=$ordered; custom=$customAnswer}
      Send-SelectionData $stream 200 @{saved=$true}
      $completed = $true; break
    } catch {
      if ($stream) { try { Send-SelectionData $stream 400 @{error='invalid_request'} } catch { } }
    } finally {
      if ($stream) { $stream.Dispose() }
      $client.Close()
    }
  }
  if (-not $completed) {
    $state = if (Test-Path -LiteralPath (Join-Path $directory 'cancel.json')) {'cancelled'} else {'expired'}
    Write-SelectionJson (Join-Path $directory 'state.json') @{state=$state; sessionId=$SessionId; confirmed=$false}
  }
} catch {
  Write-SelectionJson (Join-Path $directory 'state.json') @{state='error'; sessionId=$SessionId; confirmed=$false}
} finally { $listener.Stop() }
