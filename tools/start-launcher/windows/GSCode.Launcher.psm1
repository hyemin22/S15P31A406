Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Apps.psm1')

function Write-GSCodeJson($Path, $Value) {
  $tempPath = $Path + '.' + [Guid]::NewGuid().ToString('N') + '.tmp'
  try {
    [IO.File]::WriteAllText($tempPath, ($Value | ConvertTo-Json -Depth 20), [Text.UTF8Encoding]::new($false))
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while ($true) {
      try {
        if ([IO.File]::Exists($Path)) { [IO.File]::Replace($tempPath, $Path, [Management.Automation.Language.NullString]::Value) }
        else { [IO.File]::Move($tempPath, $Path) }
        return
      } catch {
        # 상태 조회의 짧은 읽기 잠금은 기다리되 권한 오류·지속 잠금은 성공으로 숨기지 않는다.
        $failure = $_.Exception.GetBaseException()
        if ($failure -isnot [IO.IOException] -or ($failure.HResult -band 65535) -notin @(2,32,33,80,183) -or $timer.ElapsedMilliseconds -ge 1000) { throw }
        Start-Sleep -Milliseconds 15
      }
    }
  } finally { if ([IO.File]::Exists($tempPath)) { [IO.File]::Delete($tempPath) } }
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
    if (@($values.Keys | Where-Object { $_ -notin @('requestId', 'client', 'port') }).Count -gt 0 -or -not $values.ContainsKey('requestId') -or $values.requestId -notmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' -or -not $values.ContainsKey('port') -or $values.port -notmatch '^[0-9]{5}$' -or ([int]$values.port -ne 48731 -and [int]$values.port -lt 49152) -or [int]$values.port -gt 65535) { throw '설치 확인 요청이 올바르지 않아요.' }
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
      if ($values.progressPort -notmatch '^[0-9]{5}$' -or ([int]$values.progressPort -ne 48731 -and [int]$values.progressPort -lt 49152) -or [int]$values.progressPort -gt 65535) { throw '진행 상태 포트가 올바르지 않아요.' }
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

function Get-GSCodeNormalizedPath([string]$Path) {
  if ($Path.StartsWith('\\?\')) { $Path = $Path.Substring(4) }
  return [IO.Path]::GetFullPath($Path).TrimEnd('\', '/')
}

function Initialize-GSCodeCodex([string]$Root) {
  $config = Get-GSCodeConfig $Root
  if (-not (Test-GSCodeDesktopApp 'codex')) { throw 'GSSETUP: ChatGPT 앱이 없습니다. Microsoft Store에서 설치한 뒤 다시 실행해 주세요.' }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupConnection.psm1')
  if ((Get-GSCodeSetupConnection $Root $Root 'codex').changes.Count) { throw 'GSSETUP: 다른 GSCode 서버 연결이 남아 있습니다. 설치기의 연결 전환 안내를 확인해 주세요.' }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.AppSettings.psm1')
  Set-GSCodeCodexAppSettings $Root $config.mcpUrl
  Write-GSCodeJson (Join-Path $Root 'ready.json') @{ version = $config.version; interface = 'desktop'; preparation = 'settings'; authentication = 'app' }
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

function Assert-GSCodeRepositoryOrigin([string]$Repository, [string]$CloneUrl) {
  $null = Assert-GSCodeDirectory $Repository
  if (-not (Test-Path -LiteralPath (Join-Path $Repository '.git') -PathType Container)) { throw '다운로드 위치에 다른 파일이 있어요. 기존 파일은 그대로 두었습니다.' }
  $null = Assert-GSCodeDirectory (Join-Path $Repository '.git')
  $remote = (& git -C $Repository remote get-url origin | Out-String).Trim()
  if ($LASTEXITCODE -ne 0 -or $remote -ne $CloneUrl) { throw '개발 폴더의 저장소 주소를 확인하지 못했어요. 기존 파일은 그대로 두었습니다.' }
}

function Initialize-GSCodeRepository([string]$Root, [string]$ProjectId, [string]$CloneUrl, [string]$PlanPath, [string]$ProjectName, [string]$WorkspaceRoot) {
  if ($ProjectId -notmatch '^[1-9][0-9]{0,14}$') { throw '프로젝트 번호가 올바르지 않습니다.' }
  $config = Get-GSCodeConfig $Root
  $safeUrl = Get-GSCodeRepositoryUri $CloneUrl $config.gitlabUrl
  if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'Git을 설치한 뒤 다시 실행해 주세요.' }
  # 사용자의 Git 자격 증명을 사용한다. 주소에 인증 정보를 넣지 않으며, 접근 확인 실패 시 다운로드하지 않는다.
  & git ls-remote -- $safeUrl HEAD | Out-Null
  if ($LASTEXITCODE -ne 0) { throw '저장소에 접근하지 못했어요. GitLab 초대 수락과 Git 로그인을 확인해 주세요.' }
  $projectsRoot = Assert-GSCodeDirectory (Join-Path $Root 'projects')
  $planningRoot = [IO.Path]::GetFullPath((Join-Path $Root 'workspaces')).TrimEnd('\') + '\'
  if ($WorkspaceRoot) {
    $WorkspaceRoot = [IO.Path]::GetFullPath($WorkspaceRoot).TrimEnd('\')
    if (-not $WorkspaceRoot.StartsWith($planningRoot, [StringComparison]::OrdinalIgnoreCase) -or -not (Test-Path -LiteralPath $WorkspaceRoot -PathType Container)) { throw '이 도우미의 현재 기획 작업 폴더를 지정해 주세요.' }
    $null = Assert-GSCodeDirectory $WorkspaceRoot
  }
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
    $indexPath = Join-Path $container 'GSCode.workspace.json'
    if ((Test-Path -LiteralPath $indexPath) -and ((Get-Item -LiteralPath $indexPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '작업 폴더 정보가 연결 파일입니다.' }
    $index = if (Test-Path -LiteralPath $indexPath) { Get-Content -LiteralPath $indexPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
    if ($null -ne $index -and $index.PSObject.Properties['repositoryPath']) {
      $repository = [IO.Path]::GetFullPath([string]$index.repositoryPath)
      if (-not $repository.StartsWith($planningRoot, [StringComparison]::OrdinalIgnoreCase)) { throw '저장된 개발 폴더가 기획 작업 영역을 벗어났습니다.' }
    } elseif ($WorkspaceRoot -and -not (Test-Path -LiteralPath $repository)) {
      # 프로젝트명은 기획서·인덱스에 보존하고 실제 저장소는 짧은 하위 폴더 하나만 쓴다.
      # 이전 버전에서 Clone 후 인계가 실패한 폴더가 있으면 그대로 재사용한다.
      $legacyContainer = Get-GSCodeChildPath $WorkspaceRoot ('project-' + $ProjectId)
      $legacyRepository = Get-GSCodeChildPath $legacyContainer ([string]$index.directoryName)
      $repository = if (Test-Path -LiteralPath $legacyRepository) { $legacyRepository } else { Get-GSCodeChildPath $WorkspaceRoot ('app-' + $ProjectId) }
    }
    $cloneRoot = [IO.Path]::GetDirectoryName($repository)
    $null = Assert-GSCodeDirectory $cloneRoot
    $exists = Test-Path -LiteralPath $repository
    if ($exists) { Assert-GSCodeRepositoryOrigin $repository $safeUrl }
    # Clone 전에 위치를 기록한다. 작성자 설정·PLAN 전달 실패 후에도 같은 저장소에서 재개한다.
    if ($repository.StartsWith($planningRoot, [StringComparison]::OrdinalIgnoreCase)) {
      $index | Add-Member -NotePropertyName repositoryPath -NotePropertyValue $repository -Force
      Write-GSCodeJson $indexPath $index
    }
    if (-not $exists) {
      $staging = Get-GSCodeChildPath $projectsRoot ('clone-' + [Guid]::NewGuid().ToString('N'))
      & git -c core.hooksPath=NUL clone --quiet -- $safeUrl $staging | Out-Host
      if ($LASTEXITCODE -ne 0) { throw '저장소 다운로드에 실패했어요. 다시 실행하면 재시도합니다.' }
      # 성공한 임시 폴더만 이동한다. 실패한 다운로드를 정상 저장소로 취급하지 않는다.
      Move-Item -LiteralPath $staging -Destination $repository
      # 디렉터리 이동 성공만으로 준비 완료를 반환하지 않고 실제 Git 접근까지 확인한다.
      Assert-GSCodeRepositoryOrigin $repository $safeUrl
    }
    Set-GSCodeRepositoryGitIdentity $Root $repository $ProjectId
    $plan = Copy-GSCodePlan $PlanPath $repository $Root
    return [pscustomobject]@{ workspace = $repository; planPath = $plan }
  } finally { if ($null -ne $lock) { $lock.Dispose() } }
}

function Assert-GSCodeGitIdentity($Identity) {
  if ($null -eq $Identity -or -not $Identity.PSObject.Properties['name'] -or -not $Identity.PSObject.Properties['email']) { throw 'Git 작성자 정보를 확인하지 못했어요. 포털에서 설치 파일을 다시 받아 주세요.' }
  $name = [string]$Identity.name; $email = [string]$Identity.email
  if ([string]::IsNullOrWhiteSpace($name) -or $name.Length -gt 200 -or $email.Length -gt 320 -or
      $name -match '[\p{Cc}<>]' -or $email -notmatch '^[^@\s<>]+@[^@\s<>]+\.[^@\s<>]+$') { throw 'Git 작성자 이름·이메일이 올바르지 않아요. 로그인 정보를 확인해 주세요.' }
}

function Get-GSCodeLauncherGitIdentity([string]$InstallRoot, [string]$Ticket, [string]$RequestId, [string]$Verifier) {
  if ($Ticket.Length -gt 512 -or $Ticket -cnotmatch '^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{43}$' -or
      $RequestId -cnotmatch '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' -or
      $Verifier -cnotmatch '^[A-Za-z0-9_-]{43}$') { throw '사용자 연결 요청이 올바르지 않아요.' }
  $config = Get-GSCodeConfig $InstallRoot
  $base = [Uri]$config.mcpUrl
  $url = $base.GetLeftPart([UriPartial]::Authority) + '/api/v1/plugins/gscode/launcher-identity'
  try {
    # 검증값은 이 도우미 프로세스에만 보관한다. 티켓·개인정보를 URL·명령줄·파일명에 넣지 않는다.
    $response = Invoke-WebRequest -Uri $url -Method Post -Body @{ ticket = $Ticket; requestId = $RequestId; verifier = $Verifier } -ContentType 'application/x-www-form-urlencoded' -UseBasicParsing -MaximumRedirection 0 -TimeoutSec 30
    if ($response.StatusCode -ne 200 -or $response.Content.Length -gt 4096) { throw 'Invalid identity response' }
    $identity = ($response.Content | ConvertFrom-Json).data
    Assert-GSCodeGitIdentity $identity
    return [pscustomobject]@{ formatVersion = 1; connected = $true; name = $identity.name; email = $identity.email; installRoot = [IO.Path]::GetFullPath($InstallRoot); serverUrl = $config.mcpUrl }
  } catch { throw 'Git 작성자 정보를 연결하지 못했어요. 포털에서 설치 여부 확인을 다시 눌러 주세요.' }
}

function Set-GSCodeLauncherGitIdentity([string]$InstallRoot, $Identity) {
  Assert-GSCodeGitIdentity $Identity
  $config = Get-GSCodeConfig $InstallRoot
  if ($Identity.installRoot -ine [IO.Path]::GetFullPath($InstallRoot) -or $Identity.serverUrl -cne $config.mcpUrl) { throw 'Git 작성자 정보의 설치 위치·서버가 바뀌었어요. 설치 여부 확인을 다시 눌러 주세요.' }
  $path = Get-GSCodeChildPath $InstallRoot 'git-identity.json'
  if ((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '연결 파일에는 Git 작성자 정보를 저장할 수 없어요.' }
  Write-GSCodeJson $path @{ formatVersion = 1; connected = $true; name = $Identity.name; email = $Identity.email; installRoot = [IO.Path]::GetFullPath($InstallRoot); serverUrl = $config.mcpUrl }
}

function Disable-GSCodeLauncherGitIdentity([string]$InstallRoot) {
  $path = Get-GSCodeChildPath $InstallRoot 'git-identity.json'
  if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return }
  if ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '연결 파일의 Git 작성자 정보는 변경하지 않았어요.' }
  $identity = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
  $identity | Add-Member -NotePropertyName connected -NotePropertyValue $false -Force
  Write-GSCodeJson $path $identity
}

function Save-GSCodeLauncherGitIdentity([string]$InstallRoot, [string]$Ticket, [string]$RequestId, [string]$Verifier) {
  try { Set-GSCodeLauncherGitIdentity $InstallRoot (Get-GSCodeLauncherGitIdentity $InstallRoot $Ticket $RequestId $Verifier) }
  catch { Disable-GSCodeLauncherGitIdentity $InstallRoot; throw }
}

function Set-GSCodeRepositoryGitIdentity([string]$Root, [string]$Repository, [string]$ProjectId) {
  $path = Get-GSCodeChildPath $Root 'git-identity.json'
  if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return }
  if ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '연결 파일은 Git 작성자 정보로 사용할 수 없어요.' }
  $identity = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
  if ($identity.PSObject.Properties['connected'] -and $identity.connected -ne $true) { throw 'Git 작성자 연결을 다시 확인해야 해요. 포털에서 설치 여부 확인을 눌러 주세요.' }
  Assert-GSCodeGitIdentity $identity
  $config = Get-GSCodeConfig $Root
  $workspace = Assert-GSCodeDirectory $Repository
  $prefix = [IO.Path]::GetFullPath((Join-Path $Root 'projects')).TrimEnd('\') + '\'
  $managedLocation = $workspace.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)
  $planningPrefix = [IO.Path]::GetFullPath((Join-Path $Root 'workspaces')).TrimEnd('\') + '\'
  if (-not $managedLocation -and $ProjectId -match '^[1-9][0-9]{0,14}$' -and $workspace.StartsWith($planningPrefix, [StringComparison]::OrdinalIgnoreCase)) {
    $indexPath = Get-GSCodeChildPath $prefix ('project-' + $ProjectId + '/GSCode.workspace.json')
    if ((Test-Path -LiteralPath $indexPath -PathType Leaf) -and -not ((Get-Item -LiteralPath $indexPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
      $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($indexPath))
      $index = Get-Content -LiteralPath $indexPath -Raw -Encoding UTF8 | ConvertFrom-Json
      $managedLocation = $index.PSObject.Properties['repositoryPath'] -and [IO.Path]::GetFullPath([string]$index.repositoryPath) -ieq $workspace
    }
  }
  if (-not $managedLocation -or $identity.installRoot -ine [IO.Path]::GetFullPath($Root) -or $identity.serverUrl -cne $config.mcpUrl) { throw 'GSCode가 관리하는 저장소에만 작성자를 설정할 수 있어요.' }
  $gitDir = Assert-GSCodeDirectory (Join-Path $workspace '.git')
  $gitConfig = Join-Path $gitDir 'config'
  if ((Test-Path -LiteralPath (Join-Path $gitDir 'commondir')) -or ((Test-Path -LiteralPath $gitConfig) -and ((Get-Item -LiteralPath $gitConfig -Force).Attributes -band [IO.FileAttributes]::ReparsePoint))) { throw '공유·연결 Git 설정은 변경하지 않았어요.' }
  $remote = (& git -C $workspace remote get-url origin 2>$null | Out-String).Trim()
  if ($LASTEXITCODE -ne 0) { throw '저장소 원격 주소를 확인하지 못했어요.' }
  $null = Get-GSCodeRepositoryUri $remote $config.gitlabUrl
  $managed = (& git -C $workspace config --local --get gscode.identityManaged 2>$null | Out-String).Trim() -eq 'true'
  $claimable = $true
  foreach ($key in @('name', 'email')) {
    $existing = (& git -C $workspace config --local --get ('user.' + $key) 2>$null | Out-String).Trim()
    if ($existing -and -not $managed) { $claimable = $false }
    if ($managed -or -not $existing) {
      & git -C $workspace config --local --replace-all -- ('user.' + $key) ([string]$identity.$key)
      if ($LASTEXITCODE -ne 0) { throw '저장소의 Git 작성자 설정을 저장하지 못했어요.' }
    }
  }
  if ($managed -or $claimable) {
    & git -C $workspace config --local --replace-all gscode.identityManaged true
    if ($LASTEXITCODE -ne 0) { throw 'Git 작성자 관리 상태를 기록하지 못했어요.' }
  }
}

Export-ModuleMember -Function *-GSCode*
