Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.Readiness.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.Wsl.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.ContainerRuntime.psm1')

function Get-GSCodeSetupOwner {
  $key = 'HKCU:\Software\Classes\gscode'
  if (Test-Path -LiteralPath $key) {
    return [string](Get-ItemProperty -LiteralPath $key -ErrorAction Stop).GSCodeOwner
  }
  return ''
}

function Assert-GSCodeSetupPath([string]$Path) {
  if (-not [IO.Path]::IsPathRooted($Path)) { throw 'GSSETUP: 설치 위치는 절대 경로여야 해요.' }
  $fullPath = [IO.Path]::GetFullPath($Path)
  $cursor = $fullPath
  while ($cursor) {
    if ((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'GSSETUP: 연결 폴더는 설치 위치로 사용할 수 없어요.' }
    $parent = [IO.Directory]::GetParent($cursor)
    if ($null -eq $parent) { break }
    $cursor = $parent.FullName
  }
  return $fullPath
}

function Assert-GSCodeSetupTarget([string]$SourceRoot, [string]$InstallRoot, [switch]$ForRemoval, [switch]$AllowConnectionChange) {
  $config = Assert-GSCodeBundle $SourceRoot
  $target = Assert-GSCodeSetupPath $InstallRoot
  $owner = Get-GSCodeSetupOwner
  if ($owner -and [IO.Path]::GetFullPath($owner) -ne $target) { throw 'GSSETUP: 다른 위치의 GSCode 실행 주소가 등록돼 있어요. 기존 설치 위치를 사용해 주세요.' }
  if ($ForRemoval -and -not $owner) { throw 'GSSETUP: GSCode가 등록한 설치 위치를 확인하지 못해 제거하지 않았어요.' }
  $oldPath = Join-Path $target 'bundle.json'
  if (-not $ForRemoval -and (Test-Path -LiteralPath $oldPath)) {
    $old = $null
    try { $old = Get-GSCodeConfig $target } catch {
      # 손상된 기록은 현재 등록이 소유한 위치에서만 새 묶음으로 복구한다.
      if (-not $owner) { throw }
    }
    if ($null -ne $old -and ([Uri]$old.mcpUrl).AbsoluteUri.TrimEnd('/') -cne ([Uri]$config.mcpUrl).AbsoluteUri.TrimEnd('/') -and -not $AllowConnectionChange) { throw 'GSSETUP: 다른 서버의 GSCode 도우미가 설치돼 있어요. 연결 주소를 확인해 주세요.' }
  }
  foreach ($entry in $config.files.PSObject.Properties) {
    $file = Get-GSCodeChildPath $target $entry.Name
    $null = Assert-GSCodeSetupPath ([IO.Path]::GetDirectoryName($file))
    if ((Test-Path -LiteralPath $file) -and ((Get-Item -LiteralPath $file -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'GSSETUP: 설치 위치에 연결 파일이 있어요.' }
  }
  foreach ($name in @('bundle.json', 'launcher.json', 'installation.json', 'Uninstall.exe')) {
    $file = Join-Path $target $name
    if ((Test-Path -LiteralPath $file) -and ((Get-Item -LiteralPath $file -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'GSSETUP: 설치 위치에 연결 파일이 있어요.' }
  }
  return $config
}

function Get-GSCodeSetupInstallation([string]$InstallRoot) {
  $target = Assert-GSCodeSetupPath $InstallRoot
  $owner = Get-GSCodeSetupOwner
  if ($owner -and [IO.Path]::GetFullPath($owner) -ne $target) { throw '다른 위치의 GSCode 도우미가 등록돼 있어요.' }
  foreach ($directory in @('windows', 'plugins')) { $null = Assert-GSCodeSetupPath (Join-Path $target $directory) }
  $present = [bool]$owner
  foreach ($name in @('bundle.json', 'launcher.json', 'installation.json', 'windows/Open-Uri.ps1')) {
    $path = Join-Path $target $name
    if (Test-Path -LiteralPath $path) {
      if ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '설치 위치에 연결 파일이 있어요.' }
      $present = $true
    }
  }
  $result = [ordered]@{ state = 'absent'; version = ''; clients = '' }
  if (-not $present) { return $result }
  $result.state = 'damaged'
  try {
    $config = Assert-GSCodeBundle $target
    $result.state = 'installed'
    if ($config.PSObject.Properties['launcherVersion'] -and [string]$config.launcherVersion -match '^\d+\.\d+\.\d+$') { $result.version = [string]$config.launcherVersion }
  } catch {
    # 파일 누락·손상은 신규 설치로 취급하지 않고 복구·제거 화면으로 보낸다.
  }
  $recordPath = Join-Path $target 'installation.json'
  if (Test-Path -LiteralPath $recordPath -PathType Leaf) {
    try {
      $record = Get-Content -LiteralPath $recordPath -Raw -Encoding UTF8 | ConvertFrom-Json
      if ($record.PSObject.Properties['clients']) { $result.clients = (@($record.clients | Where-Object { $_ -in @('codex', 'claude') } | Sort-Object -Unique) -join ',') }
    } catch {
      # 설치 기록을 읽지 못해도 기존 설치를 제거하거나 미설치로 단정하지 않는다.
    }
  }
  return $result
}

function Write-GSCodeSetupInspection([string]$InstallRoot, [string]$Path) {
  $lines = @('[installation]')
  foreach ($entry in (Get-GSCodeSetupInstallation $InstallRoot).GetEnumerator()) { $lines += $entry.Key + '=' + [string]$entry.Value }
  [IO.File]::WriteAllLines($Path, $lines, [Text.Encoding]::Unicode)
}

function Get-GSCodeSetupReport {
  Update-GSCodeToolPath
  $report = Get-GSCodeCheckReport
  $winget = Get-Command winget -CommandType Application -ErrorAction SilentlyContinue
  $docker = Get-GSCodeContainerRuntime
  $wsl = Get-GSCodeWslState
  return [ordered]@{
    git = $report.tools.git
    codexCli = $report.tools.codexCli
    codexDesktop = $report.tools.codexDesktop
    claudeCli = $report.tools.claudeCli
    claudeDesktop = $report.tools.claudeDesktop
    wsl = $wsl.state
    wslVersion = $wsl.version
    docker = $(if ($docker.installed) { 'detected' } else { 'notDetected' })
    dockerEngine = $(if ($docker.running) { 'running' } else { 'notRunning' })
    wingetPath = $(if ($winget) { $winget.Source } else { '' })
  }
}

function Write-GSCodeSetupReport([string]$Path) {
  $lines = @('[tools]')
  foreach ($entry in (Get-GSCodeSetupReport).GetEnumerator()) {
    $value = [string]$entry.Value
    if ($value -match '[\r\n]') { throw '설치 상태 값이 올바르지 않아요.' }
    $lines += $entry.Key + '=' + $value
  }
  [IO.File]::WriteAllLines($Path, $lines, [Text.Encoding]::Unicode)
}

function Initialize-GSCodeSetupClient([string]$Root, [ValidateSet('codex', 'claude')][string]$Client) {
  $null = Assert-GSCodeBundle $Root
  Update-GSCodeToolPath
  if ($Client -eq 'claude') {
    Import-Module (Join-Path $PSScriptRoot 'GSCode.Claude.psm1')
    Set-GSCodeClaudeLocalCa $Root
    $null = Initialize-GSCodeClaude $Root
  } else {
    Set-GSCodeLocalCa $Root
    Import-Module (Join-Path $PSScriptRoot 'GSCode.Desktop.psm1')
    $null = Set-GSCodeDesktopLocalCa $Root
    $null = Initialize-GSCodeCodex $Root
  }
}

function Write-GSCodeSetupRecord([string]$Root, [string]$Clients) {
  $selected = @($Clients.Split(',') | Where-Object { $_ })
  if (-not $selected.Count -or @($selected | Where-Object { $_ -notin @('codex', 'claude') }).Count) { throw '설치할 AI 도구를 확인해 주세요.' }
  $config = Assert-GSCodeBundle $Root
  $path = Join-Path $Root 'installation.json'
  $installed = $selected
  if (Test-Path -LiteralPath $path) {
    try {
      $old = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
      if ($old.PSObject.Properties['clients']) { $installed += @($old.clients | Where-Object { $_ -in @('codex', 'claude') }) }
    } catch {
      # 손상된 도우미 설치 기록은 복구 과정에서 다시 만든다. AI 설정·인증 파일은 아니다.
    }
  }
  Write-GSCodeJson $path @{
    launcherVersion = $config.launcherVersion
    pluginVersion = $config.version
    clients = @($installed | Sort-Object -Unique)
    updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
  }
}

Export-ModuleMember -Function *-GSCodeSetup*
