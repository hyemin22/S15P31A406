param([Parameter(Mandatory = $true)][string]$SessionFile)
$ErrorActionPreference = 'Stop'
$statusPath = $null
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Desktop.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Connection.psm1') -Force
  Update-GSCodeToolPath
  $session = Get-Content -LiteralPath $SessionFile -Raw -Encoding UTF8 | ConvertFrom-Json
  if ((Get-GSCodeClient $session) -ne 'codex') { throw 'Codex 실행 요청이 아닙니다.' }
  $root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
  $expected = Get-GSCodeChildPath (Join-Path $root 'sessions') ([IO.Path]::GetFileName($SessionFile))
  if ([IO.Path]::GetFullPath($SessionFile) -ne $expected -or $session.root -ne $root) { throw '허용되지 않은 실행 요청입니다.' }
  $statusPath = [IO.Path]::ChangeExtension($expected, 'status.json')
  Write-GSCodeJson $statusPath @{ state = 'preparing'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  Set-GSCodeLocalCa $root
  if (Set-GSCodeDesktopLocalCa $root) { throw '로컬 서버 인증서를 Codex 앱에 설정했어요. Codex 앱을 완전히 종료한 뒤 다시 열고 포털에서 기획을 이어가 주세요.' }
  $codexPath = Get-GSCodeCodex
  if (-not (Test-GSCodeDesktopInstalled)) { throw 'Codex 앱이 없어요. 포털에서 시작 도우미를 내려받아 다시 설치해 주세요.' }
  Write-GSCodeJson $statusPath @{ state = 'plugins'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $config = Get-GSCodeConfig $root
  $readyPath = Join-Path $root 'ready.json'
  $ready = if (Test-Path -LiteralPath $readyPath) { Get-Content -LiteralPath $readyPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
  if ($null -eq $ready -or $ready.version -ne $config.version -or -not $ready.PSObject.Properties['interface'] -or $ready.interface -ne 'desktop') { $codexPath = Initialize-GSCodeCodex $root }
  $servers = @((& $codexPath mcp list --json | Out-String | ConvertFrom-Json))
  if ($LASTEXITCODE -ne 0) { throw 'AI 연결 상태를 확인하지 못했어요.' }
  $server = @($servers | Where-Object { $_.name -eq 'gscode-start' })
  if ($server.Count -ne 1 -or $server[0].transport.url.TrimEnd('/') -ne $config.mcpUrl.TrimEnd('/')) { throw 'GSCode 연결이 바뀌었어요. 설치 파일을 다시 실행해 주세요.' }
  Confirm-GSCodeMcpConnection $codexPath $statusPath
  $env:GSCODE_LAUNCHER_ROOT = $root
  Set-Location -LiteralPath (Assert-GSCodeDirectory $session.workspace)
  if (-not (Test-GSCodeDesktopInstalled)) { throw 'Codex 앱이 없어요. 포털에서 시작 도우미를 내려받아 다시 설치해 주세요.' }
  $launchGuard = [IO.File]::Open(($statusPath + '.launch.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
  try {
    Write-GSCodeJson $statusPath @{ state = 'opening'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Open-GSCodeDesktop $session.workspace $session.prompt $root
    Write-GSCodeJson $statusPath @{ state = 'requested'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  } finally { $launchGuard.Dispose() }
} catch {
  $message = $_.Exception.Message
  if ($statusPath) { Write-GSCodeJson $statusPath @{ state = 'failed'; updatedAt = [DateTime]::UtcNow.ToString('o'); message = $message } }
  Add-Type -AssemblyName PresentationFramework
  $null = [System.Windows.MessageBox]::Show($message, 'GSCode 시작 안내')
  exit 1
}
