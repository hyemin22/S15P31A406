Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Write-GSCodeJson($Path, $Value) {
  $tempPath = $Path + '.' + [Guid]::NewGuid().ToString('N') + '.tmp'
  [IO.File]::WriteAllText($tempPath, ($Value | ConvertTo-Json -Depth 20), [Text.UTF8Encoding]::new($false))
  Move-Item -LiteralPath $tempPath -Destination $Path -Force
}

function Assert-GSCodeDirectory([string]$Path) {
  $fullPath = [IO.Path]::GetFullPath($Path)
  $cursor = $fullPath
  while ($cursor) {
    if ((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
      throw '연결 폴더는 사용할 수 없어요. 일반 폴더에 설치해 주세요.'
    }
    $parent = [IO.Directory]::GetParent($cursor)
    if ($null -eq $parent) { break }
    $cursor = $parent.FullName
  }
  $null = [IO.Directory]::CreateDirectory($fullPath)
  return $fullPath
}

function Get-GSCodeChildPath([string]$Root, [string]$Relative) {
  $rootPath = [IO.Path]::GetFullPath($Root).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
  $target = [IO.Path]::GetFullPath((Join-Path $rootPath $Relative))
  if (-not $target.StartsWith($rootPath, [StringComparison]::OrdinalIgnoreCase)) { throw '허용된 폴더를 벗어난 경로입니다.' }
  return $target
}

function Get-GSCodeClient($Value) {
  $client = if ($Value.PSObject.Properties['client']) { [string]$Value.client } else { 'codex' }
  if ($client -notin @('codex', 'claude')) { throw '사용할 AI 도구를 확인해 주세요.' }
  return $client
}

function Get-GSCodeInstallSettings($Config, [string]$RequestedClient) {
  $client = Get-GSCodeClient $Config
  if ($RequestedClient -and $RequestedClient -ne $client) { throw '다운로드한 AI 도구와 실행 파일이 달라요. 포털에서 해당 도구의 설치 파일을 다시 받아 주세요.' }
  $docker = $false
  if ($Config.PSObject.Properties['includeDocker']) {
    if ($Config.includeDocker -isnot [bool]) { throw '설치 묶음의 Docker 설정을 확인해 주세요.' }
    $docker = $Config.includeDocker
  }
  return [pscustomobject]@{ client = $client; includeDocker = $docker }
}

function Read-GSCodeRequest([string]$LaunchUri) {
  if ($LaunchUri.Length -gt 6000 -or $LaunchUri -match '[\x00-\x20"<>\\]' -or $LaunchUri -match '%(?![0-9a-fA-F]{2})') { throw '실행 주소가 올바르지 않아요. 포털에서 다시 시작해 주세요.' }
  $uri = $null
  if (-not [Uri]::TryCreate($LaunchUri, [UriKind]::Absolute, [ref]$uri) -or $uri.Scheme -ne 'gscode' -or $uri.UserInfo -or $uri.Fragment -or $uri.Port -ne -1 -or $uri.AbsolutePath -notin @('', '/')) { throw '지원하지 않는 실행 주소입니다.' }
  $values = @{}
  foreach ($pair in $uri.Query.TrimStart('?').Split('&')) {
    $parts = $pair -split '=', 2
    if ($parts.Count -ne 2) { throw '실행 주소의 입력이 올바르지 않아요.' }
    $key = [Uri]::UnescapeDataString($parts[0])
    $value = [Uri]::UnescapeDataString($parts[1].Replace('+', ' '))
    if ($values.ContainsKey($key) -or $value -match '[\x00-\x08\x0B\x0C\x0E-\x1F]') { throw '중복되거나 잘못된 입력입니다.' }
    $values[$key] = $value
  }
  $client = if ($values.ContainsKey('client')) { $values.client } else { 'codex' }
  if ($client -notin @('codex', 'claude')) { throw '지원하지 않는 AI 도구입니다.' }
  if ($uri.Host -eq 'check') {
    if (@($values.Keys | Where-Object { $_ -notin @('requestId', 'client', 'port') }).Count -gt 0 -or -not $values.ContainsKey('requestId') -or $values.requestId -notmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' -or -not $values.ContainsKey('port') -or $values.port -notmatch '^[0-9]{5}$' -or [int]$values.port -lt 49152 -or [int]$values.port -gt 65535) { throw '설치 확인 요청이 올바르지 않아요.' }
    return [pscustomobject]@{ action = 'check'; requestId = $values.requestId.ToLowerInvariant(); client = $client; port = [int]$values.port }
  }
  if ($uri.Host -eq 'plan') {
    if (@($values.Keys | Where-Object { $_ -notin @('requestId', 'idea', 'saveOnly', 'client', 'progressPort') }).Count -gt 0 -or -not $values.ContainsKey('requestId') -or -not $values.ContainsKey('idea')) { throw '기획 실행 정보가 올바르지 않아요.' }
    $requestGuid = [Guid]::Empty
    if (-not [Guid]::TryParseExact($values.requestId, 'D', [ref]$requestGuid) -or [string]::IsNullOrWhiteSpace($values.idea) -or $values.idea.Length -gt 500) { throw '앱 설명은 1~500자로 적어 주세요.' }
    $saveOnly = $false
    if ($values.ContainsKey('saveOnly')) {
      if ($values.saveOnly -notin @('true', 'false')) { throw '기획 저장 옵션이 올바르지 않아요.' }
      $saveOnly = $values.saveOnly -eq 'true'
    }
    $request = [pscustomobject]@{ action = 'plan'; requestId = $requestGuid.ToString('D'); idea = $values.idea.Trim(); saveOnly = $saveOnly }
    if ($values.ContainsKey('client')) { $request | Add-Member -NotePropertyName client -NotePropertyValue $client }
    if ($values.ContainsKey('progressPort')) {
      if ($values.progressPort -notmatch '^[0-9]{5}$' -or [int]$values.progressPort -lt 49152 -or [int]$values.progressPort -gt 65535) { throw '진행 상태 포트가 올바르지 않아요.' }
      $request | Add-Member -NotePropertyName progressPort -NotePropertyValue ([int]$values.progressPort)
    }
    return $request
  }
  if ($uri.Host -eq 'project' -and @($values.Keys | Where-Object { $_ -notin @('projectId', 'client') }).Count -eq 0 -and $values.ContainsKey('projectId') -and $values.projectId -match '^[1-9][0-9]{0,14}$') {
    $request = [pscustomobject]@{ action = 'project'; requestId = 'project-' + $values.projectId; projectId = $values.projectId }
    if ($values.ContainsKey('client')) { $request | Add-Member -NotePropertyName client -NotePropertyValue $client }
    return $request
  }
  throw '지원하지 않는 실행 요청입니다.'
}

function Get-GSCodeConfig([string]$Root) {
  $config = Get-Content -LiteralPath (Join-Path $Root 'bundle.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  foreach ($property in @('portalUrl', 'mcpUrl', 'gitlabUrl')) {
    $value = [string]$config.$property
    $uri = $null
    if (-not [Uri]::TryCreate($value, [UriKind]::Absolute, [ref]$uri) -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or ($uri.Scheme -ne 'https' -and -not ($uri.Scheme -eq 'http' -and $uri.Host -in @('localhost', '127.0.0.1')))) { throw '설치 묶음의 서버 설정을 확인해 주세요.' }
  }
  return $config
}

function Assert-GSCodeBundle([string]$Root) {
  $config = Get-GSCodeConfig $Root
  if ($config.schemaVersion -ne 1 -or @($config.files.PSObject.Properties).Count -eq 0) { throw '지원하지 않는 설치 묶음입니다.' }
  foreach ($entry in $config.files.PSObject.Properties) {
    $path = Get-GSCodeChildPath $Root $entry.Name
    if ($entry.Name -notmatch '^(windows/|plugins/)' -or -not (Test-Path -LiteralPath $path -PathType Leaf) -or (Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or $entry.Value -notmatch '^[a-f0-9]{64}$' -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $entry.Value) {
      throw '설치 파일이 손상되었어요. 포털에서 다시 내려받아 주세요.'
    }
    $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($path))
  }
  return $config
}

function Set-GSCodeLocalCa([string]$Root) {
  $config = Get-GSCodeConfig $Root
  # 로컬 E2E에서 이미 신뢰한 mkcert 공개 CA만 이 프로세스에 추가한다. OS 신뢰 저장소는 바꾸지 않는다.
  if (([Uri]$config.portalUrl).Host -notin @('localhost', '127.0.0.1', 'gscode.localhost') -or ([Uri]$config.mcpUrl).Host -notin @('localhost', '127.0.0.1')) { return }
  $localCa = Join-Path $env:LOCALAPPDATA 'mkcert/rootCA.pem'
  if (-not (Test-Path -LiteralPath $localCa -PathType Leaf)) { return }
  $parts = @()
  $existingCa = if ($env:CODEX_CA_CERTIFICATE) { $env:CODEX_CA_CERTIFICATE } else { $env:SSL_CERT_FILE }
  if ($existingCa -and (Test-Path -LiteralPath $existingCa -PathType Leaf)) { $parts += [IO.File]::ReadAllText($existingCa) }
  $publicCa = [IO.File]::ReadAllText($localCa)
  if ($publicCa -notmatch '-----BEGIN CERTIFICATE-----' -or $publicCa -match 'PRIVATE KEY') { throw '로컬 공개 인증서 파일을 확인해 주세요.' }
  if (-not (($parts -join [Environment]::NewLine).Contains($publicCa.Trim()))) { $parts += $publicCa }
  $bundlePath = Join-Path $Root 'local-ca.pem'
  [IO.File]::WriteAllText($bundlePath, ($parts -join [Environment]::NewLine), [Text.UTF8Encoding]::new($false))
  $env:CODEX_CA_CERTIFICATE = $bundlePath
}

function Invoke-GSCodeCodexCommand([string]$Executable, [string[]]$Arguments) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $Executable
  $start.Arguments = (@($Arguments | ForEach-Object { '"' + [regex]::Replace([regex]::Replace($_, '(\\*)"', '$1$1\"'), '(\\+)$', '$1$1') + '"' }) -join ' ')
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(40000)) { $process.Kill(); throw 'GSSETUP: Codex 응답 시간이 초과됐습니다. CLI 상태를 확인한 뒤 다시 실행해 주세요.' }
    return [pscustomobject]@{ exitCode = $process.ExitCode; output = $output.Result }
  } finally { $process.Dispose() }
}

function Get-GSCodeCodex {
  $command = Get-Command codex -ErrorAction SilentlyContinue
  if ($null -eq $command) { throw 'GSSETUP: Codex가 없어요. https://developers.openai.com/codex/cli 에서 설치한 뒤 다시 실행해 주세요.' }
  $result = Invoke-GSCodeCodexCommand $command.Source @('plugin', 'add', '--help')
  $help = $result.output
  if ($result.exitCode -ne 0 -or $help -notmatch 'marketplace') { throw 'GSSETUP: Codex를 업데이트한 뒤 다시 실행해 주세요. 플러그인 자동 설치를 지원하는 버전이 필요해요.' }
  return $command.Source
}

function Get-GSCodeNormalizedPath([string]$Path) {
  if ($Path.StartsWith('\\?\')) { $Path = $Path.Substring(4) }
  return [IO.Path]::GetFullPath($Path).TrimEnd('\', '/')
}

function Initialize-GSCodeCodex([string]$Root) {
  $config = Get-GSCodeConfig $Root
  $codexPath = Get-GSCodeCodex
  if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'GSSETUP: Git이 없어요. https://git-scm.com/downloads/win 에서 설치한 뒤 다시 실행해 주세요.' }
  $marketplacePath = Join-Path $Root 'plugins'
  $result = Invoke-GSCodeCodexCommand $codexPath @('plugin', 'marketplace', 'list', '--json')
  if ($result.exitCode -ne 0) { throw 'GSSETUP: Codex 마켓을 읽지 못했습니다. 삭제된 GSCode 경로 또는 다른 마켓의 manifest를 확인해 주세요.' }
  $markets = $result.output | ConvertFrom-Json
  # 같은 이름의 사용자 마켓을 지우거나 덮어쓰지 않는다. 설치 묶음은 전용 이름을 사용한다.
  $registered = @($markets.marketplaces | Where-Object { $_.name -eq 'gscode-start' })
  if ($registered.Count -gt 0 -and (Get-GSCodeNormalizedPath $registered[0].root) -ne (Get-GSCodeNormalizedPath $marketplacePath)) { throw 'GSSETUP: 다른 위치의 시작 도우미가 등록되어 있어요. 담당자에게 설치 위치를 확인해 주세요.' }
  if ($registered.Count -eq 0) {
    $result = Invoke-GSCodeCodexCommand $codexPath @('plugin', 'marketplace', 'add', $marketplacePath)
    if ($result.exitCode -ne 0) { throw 'GSSETUP: GSCode 설치 목록을 등록하지 못했어요.' }
  }
  $result = Invoke-GSCodeCodexCommand $codexPath @('plugin', 'add', 'gscode@gscode-start')
  if ($result.exitCode -ne 0) { throw 'GSSETUP: GSCode 플러그인을 설치하지 못했어요. 설치 파일을 다시 실행해 주세요.' }
  $result = Invoke-GSCodeCodexCommand $codexPath @('mcp', 'list', '--json')
  if ($result.exitCode -ne 0) { throw 'GSSETUP: Codex MCP 설정을 읽지 못했습니다. config.toml 형식과 권한을 확인해 주세요.' }
  $servers = @($result.output | ConvertFrom-Json)
  $existing = @($servers | Where-Object { $_.name -eq 'gscode-start' })
  if ($existing.Count -gt 0 -and ([Uri]$existing[0].transport.url).AbsoluteUri.TrimEnd('/') -cne ([Uri]$config.mcpUrl).AbsoluteUri.TrimEnd('/')) { throw 'GSSETUP: 다른 GSCode 서버가 연결되어 있어요. 기존 연결을 확인한 뒤 다시 설치해 주세요.' }
  # 호출한 실행 스크립트에도 같은 모듈이 있다. 강제 재로딩하면 호출 범위의 앱 실행 함수가 사라진다.
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Desktop.psm1')
  Set-GSCodeDesktopPolicy $codexPath $config.mcpUrl
  Write-GSCodeJson (Join-Path $Root 'ready.json') @{ version = $config.version; codexPath = $codexPath; interface = 'desktop' }
  return $codexPath
}

function ConvertTo-GSCodeFolderName([string]$Name) {
  $safeName = [regex]::Replace($Name, '[\x00-\x1F\x7F-\x9F<>:"/\\|?*]', '-')
  $safeName = [regex]::Replace($safeName, '\s+', ' ').Trim().TrimEnd(' ', '.')
  if ($safeName -match '^(CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[1-9¹²³]|LPT[1-9¹²³])(?:[ .]|$)' -or $safeName -in @('.git', 'GSCode.workspace.json', 'GSCode.request.json')) { $safeName = '_' + $safeName }
  if ($safeName.Length -gt 60) {
    $safeName = $safeName.Substring(0, 60)
    if ([char]::IsHighSurrogate($safeName[$safeName.Length - 1])) { $safeName = $safeName.Substring(0, $safeName.Length - 1) }
    $safeName = $safeName.TrimEnd(' ', '.')
  }
  if ([string]::IsNullOrWhiteSpace($safeName)) { return 'GSCode 앱' }
  return $safeName
}

function Get-GSCodeNamedWorkspace([string]$Container, [string]$Name) {
  $indexPath = Join-Path $Container 'GSCode.workspace.json'
  if (Test-Path -LiteralPath $indexPath) {
    if ((Get-Item -LiteralPath $indexPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '작업 폴더 정보가 연결 파일입니다.' }
    $index = Get-Content -LiteralPath $indexPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $folderName = [string]$index.directoryName
    if ($folderName -cne (ConvertTo-GSCodeFolderName $folderName)) { throw '저장된 작업 폴더 이름이 올바르지 않습니다.' }
  } else {
    $folderName = ConvertTo-GSCodeFolderName $Name
    Write-GSCodeJson $indexPath @{ directoryName = $folderName }
  }
  return Get-GSCodeChildPath $Container $folderName
}

function Get-GSCodeSession([string]$Root, $Request) {
  $client = Get-GSCodeClient $Request
  $workspaces = Assert-GSCodeDirectory (Join-Path $Root 'workspaces')
  if ($client -eq 'claude') { $workspaces = Assert-GSCodeDirectory (Join-Path $workspaces 'claude') }
  $container = Assert-GSCodeDirectory (Get-GSCodeChildPath $workspaces $Request.requestId)
  # 기존 대화의 경로는 유지하고, 새 대화만 읽을 수 있는 폴더 이름으로 연다.
  $workspace = if (Test-Path -LiteralPath (Join-Path $container 'GSCode.request.json')) { $container } else {
    $name = if ($Request.action -eq 'plan') { $Request.idea } else { '앱 개발 이어가기' }
    Assert-GSCodeDirectory (Get-GSCodeNamedWorkspace $container $name)
  }
  $requestFile = Join-Path $workspace 'GSCode.request.json'
  if (Test-Path -LiteralPath $requestFile) {
    $old = Get-Content -LiteralPath $requestFile -Raw -Encoding UTF8 | ConvertFrom-Json
    if (($old | ConvertTo-Json -Compress) -ne ($Request | ConvertTo-Json -Compress)) { throw '이미 사용한 실행 주소의 내용이 바뀌었어요. 포털에서 새 기획을 시작해 주세요.' }
  } else { Write-GSCodeJson $requestFile $Request }
  $prompt = if ($Request.action -eq 'plan') {
    $scope = if ($Request.saveOnly) { '프로젝트 생성 없이 기획만 저장해줘.' } else { '프로젝트는 기획을 확인하고 내 동의를 받은 뒤에만 만들어줘.' }
    'GSCode 기획 스킬로 기획을 시작해줘. GSCode.request.json의 idea는 만들고 싶은 앱 설명이야. 요청으로 기획 초안을 먼저 쓰고 추정과 미확인을 표시해줘. 데이터·보안 등 필요한 주의사항 한 문장과 기획을 함께 확인받아 저장소를 생성해줘. 기능·자료·이름별 설문은 하지 말고 디자인 시안 확인은 저장소 생성 후 개발 단계로 넘겨줘. ' + $scope
  } elseif ($Request.action -eq 'project') {
    'GSCode 개발 이어가기를 진행해줘. GSCode.request.json의 projectId로 get_project를 실제 조회하고, GitLab 초대 수락을 확인한 뒤 사용자 Git 로그인으로 접근을 확인해줘. 이 실행은 저장소 다운로드와 Codex 열기 요청이야. 인증된 응답의 repoCloneUrl과 name을 각각 -CloneUrl과 -ProjectName으로 전달해 시작 도우미 정보(JSON)의 root(없으면 환경 변수 GSCODE_LAUNCHER_ROOT) 아래 windows/Open-Project.ps1을 PowerShell 인자로 호출해 저장소를 열어줘. 접근이 안 되면 초대 수락 또는 Git 로그인을 안내하고 멈춰줘. 임의 저장소 생성이나 코드 수정은 하지 마.'
  } else { throw '지원하지 않는 작업입니다.' }
  if ($client -eq 'claude') { $prompt = $prompt.Replace('Codex 열기', 'Claude Code 열기') + ' 이 대화는 Claude Code야. Codex 도구나 인증을 사용하지 마. 시작 도우미로 저장소를 열 때 -Client claude를 전달해줘.' }
  return [pscustomobject]@{ workspace = $workspace; prompt = $prompt; requestFile = $requestFile; client = $client }
}

function Get-GSCodeEncodedCommand([string]$ScriptPath, [string]$RequestPath) {
  $literalScript = "'" + $ScriptPath.Replace("'", "''") + "'"
  $literalRequest = "'" + $RequestPath.Replace("'", "''") + "'"
  $command = '& ' + $literalScript + ' -SessionFile ' + $literalRequest
  return [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
}

function Start-GSCodeSession([string]$Root, $Session, [string]$SessionKey) {
  $client = Get-GSCodeClient $Session
  if ($SessionKey -notmatch '^[a-zA-Z0-9-]+$') { throw '올바르지 않은 작업 이름입니다.' }
  if ($client -eq 'claude') { $SessionKey += '-claude' }
  $stateRoot = Assert-GSCodeDirectory (Join-Path $Root 'sessions')
  $lockPath = Join-Path $stateRoot ($SessionKey + '.lock')
  $lock = $null
  try {
    try { $lock = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None) } catch [IO.IOException] { return $false }
    $sessionFile = Join-Path $stateRoot ($SessionKey + '.json')
    $processFile = Join-Path $stateRoot ($SessionKey + '.process.json')
    if (Test-Path -LiteralPath $processFile) {
      $previous = Get-Content -LiteralPath $processFile -Raw -Encoding UTF8 | ConvertFrom-Json
      $running = Get-Process -Id $previous.processId -ErrorAction SilentlyContinue
      if ($running -and $running.StartTime.ToUniversalTime().Ticks.ToString() -eq $previous.startedAt) { return $false }
    }
    Write-GSCodeJson $sessionFile @{ root = $Root; workspace = $Session.workspace; prompt = $Session.prompt; client = $client }
    Write-GSCodeJson ([IO.Path]::ChangeExtension($sessionFile, 'status.json')) @{ state = 'preparing'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    $runner = if ($client -eq 'claude') { 'windows/Run-Claude.ps1' } else { 'windows/Run-Codex.ps1' }
    $encoded = Get-GSCodeEncodedCommand (Join-Path $Root $runner) $sessionFile
    # 짧게 열린 터미널이 닫히며 다음 콘솔 초기화와 경합하지 않도록 콘솔 없이 실행한다.
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = Join-Path $PSHOME 'powershell.exe'
    $start.Arguments = '-NoProfile -NonInteractive -STA -ExecutionPolicy Bypass -EncodedCommand ' + $encoded
    $start.WorkingDirectory = $Session.workspace
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $process = [Diagnostics.Process]::Start($start)
    try {
      $startedAt = $process.StartTime.ToUniversalTime().Ticks.ToString()
      if ($process.WaitForExit(500) -and $process.ExitCode -ne 0) {
        throw '시작 도우미를 실행하지 못했어요. 잠시 후 다시 눌러 주세요.'
      }
      Write-GSCodeJson $processFile @{ processId = $process.Id; startedAt = $startedAt }
      return $true
    } finally { $process.Dispose() }
  } finally { if ($null -ne $lock) { $lock.Dispose() } }
}

function Get-GSCodeRepositoryUri([string]$CloneUrl, [string]$GitLabUrl) {
  $uri = $null
  $allowed = [Uri]$GitLabUrl
  if (-not [Uri]::TryCreate($CloneUrl, [UriKind]::Absolute, [ref]$uri) -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $CloneUrl -match '[\x00-\x20]' -or $CloneUrl -match '%|\\' -or $uri.GetLeftPart([UriPartial]::Authority) -ne $allowed.GetLeftPart([UriPartial]::Authority) -or $uri.AbsolutePath -notmatch '^/[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)+\.git$' -or $uri.AbsolutePath.Split('/') -contains '..' -or $uri.AbsolutePath.Split('/') -contains '.') { throw '플랫폼에서 확인한 GitLab 저장소 주소만 사용할 수 있어요.' }
  if ($uri.Scheme -ne 'https' -and -not ($uri.Scheme -eq 'http' -and $uri.Host -in @('localhost', '127.0.0.1'))) { throw 'HTTPS GitLab 주소가 필요합니다.' }
  if ($allowed.AbsolutePath -ne '/' -and -not $uri.AbsolutePath.StartsWith($allowed.AbsolutePath.TrimEnd('/') + '/', [StringComparison]::Ordinal)) { throw '허용된 GitLab 경로가 아닙니다.' }
  return $uri.AbsoluteUri
}

function Copy-GSCodePlan([string]$Source, [string]$Repository, [string]$Root) {
  if (-not $Source) { return $null }
  $sourcePath = [IO.Path]::GetFullPath($Source)
  $workspaceRoot = (Join-Path $Root 'workspaces').TrimEnd('\') + '\'
  if (-not $sourcePath.StartsWith($workspaceRoot, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($sourcePath) -notmatch '^PLAN(?:\.draft(?:-[0-9]+)?)?\.md$' -or -not (Test-Path -LiteralPath $sourcePath -PathType Leaf) -or (Get-Item -LiteralPath $sourcePath).Length -gt 1048576) { throw '이 도우미에서 작성한 기획서만 옮길 수 있어요.' }
  $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($sourcePath))
  if ((Get-Item -LiteralPath $sourcePath).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '연결 파일은 기획서로 옮길 수 없어요.' }
  $hash = (Get-FileHash -LiteralPath $sourcePath -Algorithm SHA256).Hash
  $target = Join-Path $Repository 'PLAN.md'
  if (Test-Path -LiteralPath $target) {
    if ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '기존 기획서가 연결 파일입니다.' }
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -eq $hash) { return $target }
    $target = Join-Path $Repository ('PLAN.imported-' + $hash.Substring(0, 12).ToLowerInvariant() + '.md')
  }
  if (Test-Path -LiteralPath $target) {
    if ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $hash) { throw '같은 이름의 파일이 있어 기획서를 덮어쓰지 않았어요.' }
  } else { [IO.File]::Copy($sourcePath, $target, $false) }
  return $target
}

function Initialize-GSCodeRepository([string]$Root, [string]$ProjectId, [string]$CloneUrl, [string]$PlanPath, [string]$ProjectName) {
  if ($ProjectId -notmatch '^[1-9][0-9]{0,14}$') { throw '프로젝트 번호가 올바르지 않습니다.' }
  $config = Get-GSCodeConfig $Root
  $safeUrl = Get-GSCodeRepositoryUri $CloneUrl $config.gitlabUrl
  if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'Git을 설치한 뒤 다시 실행해 주세요.' }
  # 사용자의 Git 자격 증명을 사용한다. 주소에 인증 정보를 넣지 않으며, 접근 확인 실패 시 다운로드하지 않는다.
  & git ls-remote -- $safeUrl HEAD | Out-Null
  if ($LASTEXITCODE -ne 0) { throw '저장소에 접근하지 못했어요. GitLab 초대 수락과 Git 로그인을 확인해 주세요.' }
  $projectsRoot = Assert-GSCodeDirectory (Join-Path $Root 'projects')
  $container = Get-GSCodeChildPath $projectsRoot ('project-' + $ProjectId)
  $lock = $null
  try {
    $lock = [IO.File]::Open(($container + '.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    if ((Test-Path -LiteralPath $container) -and -not (Test-Path -LiteralPath (Join-Path $container '.git')) -and -not (Test-Path -LiteralPath (Join-Path $container 'GSCode.workspace.json'))) { throw '다운로드 위치에 다른 파일이 있어요. 기존 파일은 그대로 두었습니다.' }
    $null = Assert-GSCodeDirectory $container
    $repository = if (Test-Path -LiteralPath (Join-Path $container '.git')) { $container } else {
      if ([string]::IsNullOrWhiteSpace($ProjectName)) { $ProjectName = [IO.Path]::GetFileNameWithoutExtension(([Uri]$safeUrl).AbsolutePath) }
      Get-GSCodeNamedWorkspace $container $ProjectName
    }
    if (Test-Path -LiteralPath $repository) {
      $null = Assert-GSCodeDirectory $repository
      if (-not (Test-Path -LiteralPath (Join-Path $repository '.git') -PathType Container)) { throw '다운로드 위치에 다른 파일이 있어요. 기존 파일은 그대로 두었습니다.' }
      $null = Assert-GSCodeDirectory (Join-Path $repository '.git')
      $remote = (& git -C $repository remote get-url origin | Out-String).Trim()
      if ($LASTEXITCODE -ne 0 -or $remote -ne $safeUrl) { throw '기존 폴더의 저장소가 달라요. 기존 파일은 그대로 두었습니다.' }
    } else {
      $staging = Get-GSCodeChildPath $projectsRoot ('clone-' + [Guid]::NewGuid().ToString('N'))
      & git -c core.hooksPath=NUL clone --quiet -- $safeUrl $staging | Out-Host
      if ($LASTEXITCODE -ne 0) { throw '저장소 다운로드에 실패했어요. 다시 실행하면 재시도합니다.' }
      # 성공한 임시 폴더만 이동한다. 실패한 다운로드를 정상 저장소로 취급하지 않는다.
      Move-Item -LiteralPath $staging -Destination $repository
    }
    $plan = Copy-GSCodePlan $PlanPath $repository $Root
    return [pscustomobject]@{ workspace = $repository; planPath = $plan }
  } finally { if ($null -ne $lock) { $lock.Dispose() } }
}

Export-ModuleMember -Function *-GSCode*
