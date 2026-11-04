Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')

function ConvertTo-GSCodeClaudeArgument([string]$Value) {
  if ($Value -match '[\x00-\x1f]') { throw 'Claude 실행 인자를 확인해 주세요.' }
  return '"' + [regex]::Replace([regex]::Replace($Value, '(\\*)"', '$1$1\"'), '(\\+)$', '$1$1') + '"'
}

function Invoke-GSCodeClaudeCli([string]$ClaudePath, [string[]]$Arguments, [int]$TimeoutMilliseconds = 40000) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $ClaudePath
  $start.Arguments = (@($Arguments | ForEach-Object { ConvertTo-GSCodeClaudeArgument $_ }) -join ' ')
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit($TimeoutMilliseconds)) { $process.Kill(); throw 'Claude 연결 준비 시간이 초과됐어요. 로그인·서버 상태를 확인한 뒤 다시 실행해 주세요.' }
    return [pscustomobject]@{ exitCode = $process.ExitCode; output = $output.Result }
  } finally { $process.Dispose() }
}

function Get-GSCodeClaude {
  $command = Get-Command claude -ErrorAction SilentlyContinue
  if (-not $command) { throw 'Claude Code가 없어요. Claude용 설치 도우미를 실행해 주세요.' }
  $help = Invoke-GSCodeClaudeCli $command.Source @('plugin', 'install', '--help')
  if ($help.exitCode -ne 0 -or $help.output -notmatch '--config') { throw 'Claude Code를 업데이트한 뒤 시작 도우미를 다시 실행해 주세요.' }
  return $command.Source
}

function Set-GSCodeClaudeLocalCa([string]$Root) {
  $config = Get-GSCodeConfig $Root
  if (([Uri]$config.portalUrl).Host -notin @('localhost', '127.0.0.1', 'gscode.localhost') -or ([Uri]$config.mcpUrl).Host -notin @('localhost', '127.0.0.1')) { return }
  $localCa = Join-Path $env:LOCALAPPDATA 'mkcert/rootCA.pem'
  if (-not (Test-Path -LiteralPath $localCa -PathType Leaf)) { return }
  $parts = @()
  if ($env:NODE_EXTRA_CA_CERTS) {
    if (-not (Test-Path -LiteralPath $env:NODE_EXTRA_CA_CERTS -PathType Leaf)) { throw '기존 Claude 공개 인증서를 찾지 못했어요. 인증서 설정을 확인해 주세요.' }
    $parts += [IO.File]::ReadAllText($env:NODE_EXTRA_CA_CERTS)
  }
  $parts += [IO.File]::ReadAllText($localCa)
  foreach ($part in $parts) {
    if ($part -notmatch '-----BEGIN CERTIFICATE-----' -or $part -match 'PRIVATE KEY') { throw 'Claude 연결에는 공개 CA 인증서만 사용할 수 있어요.' }
  }
  $path = Join-Path $Root 'claude-ca.pem'
  [IO.File]::WriteAllText($path, (($parts | Select-Object -Unique) -join [Environment]::NewLine), [Text.UTF8Encoding]::new($false))
  $env:NODE_EXTRA_CA_CERTS = $path
}

function Set-GSCodeClaudeWorkspace([string]$Root, [string]$Workspace) {
  $workspacePath = Assert-GSCodeDirectory $Workspace
  $folder = Assert-GSCodeDirectory (Join-Path $workspacePath '.claude')
  $settingsPath = Join-Path $folder 'settings.local.json'
  if ((Test-Path -LiteralPath $settingsPath) -and ((Get-Item -LiteralPath $settingsPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Claude 로컬 설정이 연결 파일입니다.' }
  $settings = if (Test-Path -LiteralPath $settingsPath) { Get-Content -Raw -Encoding UTF8 -LiteralPath $settingsPath | ConvertFrom-Json } else { [pscustomobject]@{} }
  if ($settings -isnot [pscustomobject]) { throw '기존 Claude 로컬 설정 형식을 확인해 주세요.' }
  if ($env:NODE_EXTRA_CA_CERTS) {
    $publicCa = [IO.File]::ReadAllText($env:NODE_EXTRA_CA_CERTS)
    if ($publicCa -notmatch '-----BEGIN CERTIFICATE-----' -or $publicCa -match 'PRIVATE KEY') { throw 'Claude 연결에는 공개 CA 인증서만 사용할 수 있어요.' }
    if (-not $settings.PSObject.Properties['env']) { $settings | Add-Member -NotePropertyName env -NotePropertyValue ([pscustomobject]@{}) }
    if ($settings.env -isnot [pscustomobject]) { throw '기존 Claude 환경 설정 형식을 확인해 주세요.' }
    $previous = if ($settings.env.PSObject.Properties['NODE_EXTRA_CA_CERTS']) { [string]$settings.env.NODE_EXTRA_CA_CERTS } else { '' }
    if ($previous -and $previous -ne $env:NODE_EXTRA_CA_CERTS) {
      if (-not (Test-Path -LiteralPath $previous -PathType Leaf)) { throw '앱 폴더의 기존 Claude 인증서를 찾지 못했어요.' }
      $oldCa = [IO.File]::ReadAllText($previous)
      if ($oldCa -notmatch '-----BEGIN CERTIFICATE-----' -or $oldCa -match 'PRIVATE KEY') { throw '기존 Claude 설정에는 공개 CA만 사용할 수 있어요.' }
      $current = [IO.File]::ReadAllText($env:NODE_EXTRA_CA_CERTS)
      if (-not $current.Contains($oldCa.Trim())) { [IO.File]::WriteAllText($env:NODE_EXTRA_CA_CERTS, ($oldCa.TrimEnd() + [Environment]::NewLine + $current), [Text.UTF8Encoding]::new($false)) }
    }
    $settings.env | Add-Member -NotePropertyName NODE_EXTRA_CA_CERTS -NotePropertyValue $env:NODE_EXTRA_CA_CERTS -Force
    Write-GSCodeJson $settingsPath $settings
    $exclude = Join-Path $workspacePath '.git/info/exclude'
    if (Test-Path -LiteralPath $exclude -PathType Leaf) {
      $existing = [IO.File]::ReadAllText($exclude)
      if ($existing -notmatch '(?m)^/?[.]claude/settings[.]local[.]json\r?$') { [IO.File]::AppendAllText($exclude, ([Environment]::NewLine + '/.claude/settings.local.json' + [Environment]::NewLine)) }
    }
  }
}

function Initialize-GSCodeClaude([string]$Root) {
  $config = Assert-GSCodeBundle $Root
  $cli = Get-GSCodeClaude
  $marketplace = Assert-GSCodeDirectory (Join-Path $Root 'claude/plugins')
  foreach ($entry in $config.files.PSObject.Properties) {
    if (-not $entry.Name.StartsWith('plugins/') -or $entry.Name.StartsWith('plugins/.agents/')) { continue }
    $target = Get-GSCodeChildPath $marketplace $entry.Name.Substring('plugins/'.Length)
    $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($target))
    if ((Test-Path -LiteralPath $target) -and ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'GSSETUP: Claude 설치 폴더에 연결 파일이 있어요.' }
    [IO.File]::Copy((Get-GSCodeChildPath $Root $entry.Name), $target, $true)
  }
  $catalogPath = Join-Path $marketplace '.claude-plugin/marketplace.json'
  $catalog = Get-Content -Raw -Encoding UTF8 -LiteralPath $catalogPath | ConvertFrom-Json
  $catalog.name = 'gscode-start-claude'
  Write-GSCodeJson $catalogPath $catalog
  # 전용 user-scope MCP 하나만 사용한다. 원본·Codex·기존 Claude 플러그인 설정은 수정하지 않는다.
  Write-GSCodeJson (Join-Path $marketplace 'gscode/.mcp.json') @{ mcpServers = @{} }
  $markets = Invoke-GSCodeClaudeCli $cli @('plugin', 'marketplace', 'list', '--json')
  if ($markets.exitCode -ne 0) { throw 'GSSETUP: Claude 설치 목록을 확인하지 못했어요.' }
  $registered = @(($markets.output | ConvertFrom-Json) | Where-Object { $_.name -eq 'gscode-start-claude' })
  if ($registered.Count) {
    $saved = $registered[0]
    $path = if ($saved.PSObject.Properties['installLocation']) { [string]$saved.installLocation } elseif ($saved.PSObject.Properties['source'] -and $saved.source.PSObject.Properties['path']) { [string]$saved.source.path } else { '' }
    if (-not $path -or (Get-GSCodeNormalizedPath $path) -ne (Get-GSCodeNormalizedPath $marketplace)) { throw 'GSSETUP: 다른 Claude 시작 도우미가 등록돼 있어요. 설치 위치를 확인해 주세요.' }
    $updated = Invoke-GSCodeClaudeCli $cli @('plugin', 'marketplace', 'update', 'gscode-start-claude')
    if ($updated.exitCode -ne 0) { throw 'GSSETUP: Claude 전용 설치 목록을 갱신하지 못했어요.' }
  } else {
    $added = Invoke-GSCodeClaudeCli $cli @('plugin', 'marketplace', 'add', $marketplace)
    if ($added.exitCode -ne 0) { throw 'GSSETUP: Claude 전용 설치 목록을 등록하지 못했어요.' }
  }
  $installed = Invoke-GSCodeClaudeCli $cli @('plugin', 'install', 'gscode@gscode-start-claude', '--scope', 'user', '--config', ('server_url=' + $config.mcpUrl))
  if ($installed.exitCode -ne 0) { throw 'GSSETUP: Claude GSCode 플러그인을 설치하지 못했어요. Claude 버전과 회사 정책을 확인해 주세요.' }
  $updated = Invoke-GSCodeClaudeCli $cli @('plugin', 'update', 'gscode@gscode-start-claude', '--scope', 'user')
  if ($updated.exitCode -ne 0) { throw 'GSSETUP: Claude GSCode 플러그인을 갱신하지 못했어요.' }
  $server = Invoke-GSCodeClaudeCli $cli @('mcp', 'get', 'gscode-start-claude')
  if ($server.exitCode -eq 0) {
    $urlMatch = [regex]::Match($server.output, '(?im)^\s*URL:\s*(\S+)\s*$')
    if (-not $urlMatch.Success -or ([Uri]$urlMatch.Groups[1].Value).AbsoluteUri.TrimEnd('/') -cne ([Uri]$config.mcpUrl).AbsoluteUri.TrimEnd('/')) { throw 'GSSETUP: Claude의 GSCode 서버가 달라요. 기존 연결을 확인해 주세요.' }
  } else {
    $added = Invoke-GSCodeClaudeCli $cli @('mcp', 'add', '--transport', 'http', '--scope', 'user', 'gscode-start-claude', $config.mcpUrl)
    if ($added.exitCode -ne 0) { throw 'GSSETUP: Claude 전용 GSCode 연결을 등록하지 못했어요.' }
  }
  Write-GSCodeJson (Join-Path $Root 'ready-claude.json') @{ version = $config.version; claudePath = $cli; interface = 'desktop'; client = 'claude' }
  return $cli
}

function Get-GSCodeClaudeMcpState([string]$ClaudePath) {
  $result = Invoke-GSCodeClaudeCli $ClaudePath @('mcp', 'get', 'gscode-start-claude')
  if ($result.exitCode -ne 0) { return 'unavailable' }
  if ($result.output -match 'Status:\s*[^\r\n]*(?:Needs authentication|Not authenticated|Authentication required)') { return 'reauth' }
  if ($result.output -match '(?m)^\s*Status:\s*(?:[✓√]\s*)?Connected\s*$') { return 'ready' }
  return 'unavailable'
}

function Invoke-GSCodeClaudeLogin([string]$ClaudePath, [int]$TimeoutMilliseconds = 300000) {
  # OAuth는 실제 터미널이 필요하다. 출력만 숨기면 headless URL 입력 대기를 사용자가 볼 수 없다.
  $process = Start-Process -FilePath $ClaudePath -ArgumentList @('mcp', 'login', 'gscode-start-claude') -WindowStyle Normal -PassThru -ErrorAction Stop
  try {
    $null = $process.Handle
    if (-not $process.WaitForExit($TimeoutMilliseconds)) {
      $process.Kill()
      throw 'Claude 연결 동의 시간이 지났어요. 로그인 창에서 연결 동의를 마친 뒤 다시 실행해 주세요.'
    }
    if ($process.ExitCode -ne 0) { throw 'Claude 연결 동의를 마치지 못했어요. 로그인 창의 안내를 확인한 뒤 다시 실행해 주세요.' }
  } finally { $process.Dispose() }
}

function Confirm-GSCodeClaudeConnection([string]$ClaudePath, [string]$StatusPath) {
  Write-GSCodeJson $StatusPath @{ state = 'checking'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $state = Get-GSCodeClaudeMcpState $ClaudePath
  if ($state -eq 'reauth') {
    Write-GSCodeJson $StatusPath @{ state = 'connecting'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Invoke-GSCodeClaudeLogin $ClaudePath
    $state = Get-GSCodeClaudeMcpState $ClaudePath
  }
  if ($state -ne 'ready') { throw 'Claude에서 GSCode에 연결하지 못했어요. /mcp에서 연결·인증서·서버 상태를 확인한 뒤 다시 실행해 주세요.' }
}

function Get-GSCodeClaudeDesktopUri([string]$Workspace, [string]$Prompt, [string]$Root) {
  $path = [IO.Path]::GetFullPath($Workspace)
  if (-not [IO.Path]::IsPathRooted($Workspace) -or -not (Test-Path -LiteralPath $path -PathType Container) -or [string]::IsNullOrWhiteSpace($Prompt)) { throw 'Claude 작업 폴더와 시작 문구를 확인해 주세요.' }
  $context = @{ root = [IO.Path]::GetFullPath($Root); client = 'claude' } | ConvertTo-Json -Compress
  $text = $Prompt + [Environment]::NewLine + '시작 도우미 정보(JSON): ' + $context
  if ($text.Length -gt 13000) { throw 'Claude 시작 문구가 너무 길어요.' }
  return 'claude://code/new?folder=' + [Uri]::EscapeDataString($path) + '&q=' + [Uri]::EscapeDataString($text)
}

function Open-GSCodeClaudeDesktop([string]$Workspace, [string]$Prompt, [string]$Root) {
  Start-Process -FilePath (Get-GSCodeClaudeDesktopUri $Workspace $Prompt $Root) -ErrorAction Stop
}

Export-ModuleMember -Function *-GSCodeClaude*
