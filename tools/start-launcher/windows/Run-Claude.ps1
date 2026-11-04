param([Parameter(Mandatory = $true)][string]$SessionFile)
$ErrorActionPreference = 'Stop'
$statusPath = $null
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Claude.psm1') -Force
  Update-GSCodeToolPath
  $session = Get-Content -Raw -Encoding UTF8 -LiteralPath $SessionFile | ConvertFrom-Json
  if ((Get-GSCodeClient $session) -ne 'claude') { throw 'Claude 실행 요청이 아닙니다.' }
  $root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
  $expected = Get-GSCodeChildPath (Join-Path $root 'sessions') ([IO.Path]::GetFileName($SessionFile))
  if ([IO.Path]::GetFullPath($SessionFile) -ne $expected -or $session.root -ne $root) { throw '허용되지 않은 실행 요청입니다.' }
  $statusPath = [IO.Path]::ChangeExtension($expected, 'status.json')
  Write-GSCodeJson $statusPath @{ state = 'preparing'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  Set-GSCodeClaudeLocalCa $root
  $null = Get-GSCodeClaude
  if (-not (Test-GSCodeClaudeDesktopInstalled)) { throw 'Claude 앱이 없어요. Claude용 설치 도우미를 실행해 주세요.' }
  Write-GSCodeJson $statusPath @{ state = 'plugins'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $config = Assert-GSCodeBundle $root
  $readyPath = Join-Path $root 'ready-claude.json'
  $ready = if (Test-Path -LiteralPath $readyPath) { Get-Content -Raw -Encoding UTF8 -LiteralPath $readyPath | ConvertFrom-Json } else { $null }
  $claudePath = if ($null -eq $ready -or $ready.version -ne $config.version) { Initialize-GSCodeClaude $root } else { Get-GSCodeClaude }
  Confirm-GSCodeClaudeConnection $claudePath $statusPath
  Set-Location -LiteralPath (Assert-GSCodeDirectory $session.workspace)
  Set-GSCodeClaudeWorkspace $root $session.workspace
  if (-not (Test-GSCodeClaudeDesktopInstalled)) { throw 'Claude 앱이 없어요. Claude용 설치 도우미를 실행해 주세요.' }
  $launchGuard = [IO.File]::Open(($statusPath + '.launch.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
  try {
    Write-GSCodeJson $statusPath @{ state = 'opening'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Open-GSCodeClaudeDesktop $session.workspace $session.prompt $root
    Write-GSCodeJson $statusPath @{ state = 'requested'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  } finally { $launchGuard.Dispose() }
} catch {
  $message = $_.Exception.Message
  if ($statusPath) { Write-GSCodeJson $statusPath @{ state = 'failed'; client = 'claude'; updatedAt = [DateTime]::UtcNow.ToString('o'); message = $message } }
  Add-Type -AssemblyName PresentationFramework
  $null = [System.Windows.MessageBox]::Show($message, 'GSCode Claude 시작 안내')
  exit 1
}
