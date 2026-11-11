param([Parameter(Mandatory = $true)][string]$SessionFile)
$ErrorActionPreference = 'Stop'
$statusPath = $null
$phase = 'prepare'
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
  if (-not (Test-GSCodeDesktopInstalled)) { throw 'Codex 앱이 없어요. 포털에서 시작 도우미를 내려받아 다시 설치해 주세요.' }
  Write-GSCodeJson $statusPath @{ state = 'plugins'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  $config = Get-GSCodeConfig $root
  $readyPath = Join-Path $root 'ready.json'
  $ready = if (Test-Path -LiteralPath $readyPath) { Get-Content -LiteralPath $readyPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
  if ($null -eq $ready -or $ready.version -ne $config.version -or -not $ready.PSObject.Properties['interface'] -or $ready.interface -ne 'desktop' -or -not $ready.PSObject.Properties['preparation']) { Initialize-GSCodeCodex $root }
  $env:GSCODE_LAUNCHER_ROOT = $root
  Set-Location -LiteralPath (Assert-GSCodeDirectory $session.workspace)
  if (-not (Test-GSCodeDesktopInstalled)) { throw 'Codex 앱이 없어요. 포털에서 시작 도우미를 내려받아 다시 설치해 주세요.' }
  # 기획 대화를 열기 전에 앱과 같은 설정·자격 증명으로 실제 GSCode 연결과 필수 도구를 확인한다.
  # 설정 준비나 앱 열기 요청만으로는 도구 호출 성공을 보장하지 못한다.
  $phase = 'engine'
  try { $engine = Get-GSCodeChatGptEngine } catch { throw (New-GSCodeConnectionError 'engine-missing') }
  $phase = 'config'
  if ((Get-GSCodeMcpServerUrl $engine).TrimEnd('/') -ne $config.mcpUrl.TrimEnd('/')) { throw (New-GSCodeConnectionError 'config') }
  $phase = 'connection'
  $null = Confirm-GSCodeMcpConnection $engine $statusPath
  $phase = 'open'
  $launchGuard = [IO.File]::Open(($statusPath + '.launch.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
  try {
    Write-GSCodeJson $statusPath @{ state = 'opening'; updatedAt = [DateTime]::UtcNow.ToString('o') }
    Open-GSCodeDesktop $session.workspace $session.prompt $root
    Write-GSCodeJson $statusPath @{ state = 'requested'; updatedAt = [DateTime]::UtcNow.ToString('o') }
  } finally { $launchGuard.Dispose() }
} catch {
  $message = $_.Exception.Message
  # 실패 분류와 단계만 남긴다. 연결 오류 안내는 분류별 고정 문구이고 원문 stderr·토큰·인증 URL은 담지 않는다.
  $failure = if (Get-Command Get-GSCodeConnectionErrorCode -ErrorAction SilentlyContinue) { Get-GSCodeConnectionErrorCode $_ } else { $null }
  # 기획 시작과 개발 이어가기가 같은 진입점을 쓰므로 어느 쪽에도 맞는 문구로 앞에 붙인다.
  if ($failure) { $message = 'Codex 대화를 열지 않았어요. ' + $message }
  if ($statusPath) {
    $status = @{ state = 'failed'; updatedAt = [DateTime]::UtcNow.ToString('o'); message = $message; phase = $phase }
    if ($failure) { $status.failure = $failure }
    Write-GSCodeJson $statusPath $status
  }
  Add-Type -AssemblyName PresentationFramework
  $null = [System.Windows.MessageBox]::Show($message, 'GSCode 시작 안내')
  exit 1
}
