Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')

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
  if (-not (Test-GSCodeDesktopApp 'claude')) { throw 'GSSETUP: Claude 데스크톱 앱이 없습니다. 공식 앱 설치를 마친 뒤 다시 실행해 주세요.' }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupConnection.psm1')
  if ((Get-GSCodeSetupConnection $Root $Root 'claude').changes.Count) { throw 'GSSETUP: 다른 Claude GSCode 연결이 남아 있습니다. 설치기의 연결 전환 안내를 확인해 주세요.' }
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
  # 플랫폼 연결만 전용 user-scope MCP로 분리하고 로컬 선택 MCP는 보존한다.
  $mcpPath = Join-Path $marketplace 'gscode/.mcp.json'
  $mcpConfig = Get-Content -Raw -Encoding UTF8 -LiteralPath $mcpPath | ConvertFrom-Json
  $mcpConfig.mcpServers.PSObject.Properties.Remove('gscode')
  Write-GSCodeJson $mcpPath $mcpConfig
  Import-Module (Join-Path $PSScriptRoot 'GSCode.AppSettings.psm1')
  Set-GSCodeClaudeAppSettings $Root $config.mcpUrl
  Write-GSCodeJson (Join-Path $Root 'ready-claude.json') @{ version = $config.version; interface = 'desktop'; client = 'claude'; preparation = 'settings'; authentication = 'app' }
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
