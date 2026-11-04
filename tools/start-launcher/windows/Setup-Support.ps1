param(
  [Parameter(Mandatory)][ValidateSet('Inspect', 'Probe', 'PrepareWsl', 'StartDocker', 'ValidateTarget', 'ValidateRemoval', 'DownloadCodex', 'Configure', 'Record', 'ConnectionPlan', 'BeginConnection', 'RollbackConnection')][string]$Action,
  [string]$InstallRoot,
  [string]$ResultPath,
  [ValidateSet('codex', 'claude')][string]$Client,
  [string]$Clients,
  [string]$Transaction,
  [switch]$AllowConnectionChange
)
$ErrorActionPreference = 'Stop'
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Setup.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupConnection.psm1')
  switch ($Action) {
    'PrepareWsl' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Wsl.psm1') -Force
      exit (Initialize-GSCodeWsl)
    }
    'StartDocker' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1')
      Start-GSCodeDockerDesktop
    }
    'ConnectionPlan' { Write-GSCodeSetupConnection (Split-Path -Parent $PSScriptRoot) $InstallRoot $Clients $ResultPath }
    'BeginConnection' { Start-GSCodeSetupConnection (Split-Path -Parent $PSScriptRoot) $InstallRoot $Clients $Transaction -AllowConnectionChange:$AllowConnectionChange -PlanPath $ResultPath }
    'RollbackConnection' { Restore-GSCodeSetupConnection $Transaction }
    'Inspect' { Write-GSCodeSetupInspection $InstallRoot $ResultPath }
    'Probe' { Write-GSCodeSetupReport $ResultPath }
    'ValidateTarget' { $null = Assert-GSCodeSetupTarget (Split-Path -Parent $PSScriptRoot) $InstallRoot -AllowConnectionChange:$AllowConnectionChange }
    'ValidateRemoval' { $null = Assert-GSCodeSetupTarget (Split-Path -Parent $PSScriptRoot) $InstallRoot -ForRemoval }
    'DownloadCodex' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1')
      $download = Get-GSCodeCodexInstaller ([IO.Path]::GetDirectoryName($ResultPath))
      [IO.File]::Copy($download, $ResultPath, $true)
      Remove-Item -LiteralPath $download -Force
    }
    'Configure' {
      if ($Transaction) { Set-GSCodeSetupConnection $InstallRoot $Client $Transaction }
      try { Initialize-GSCodeSetupClient $InstallRoot $Client *> $null }
      finally { if ($Transaction) { Save-GSCodeSetupCheckpoint $Transaction $Client } }
    }
    'Record' { Write-GSCodeSetupRecord $InstallRoot $Clients }
  }
} catch {
  # NSIS는 종료 코드와 고정 안내만 표시한다. 외부 CLI 출력·인증 값은 설치 로그에 옮기지 않는다.
  $message = switch ($Action) {
    'ConnectionPlan' { '기존 AI 연결을 읽지 못했습니다. 설정 형식·접근 권한을 확인해 주세요.' }
    'BeginConnection' { 'AI 연결 백업에 실패했습니다. 디스크 공간·설정 접근 권한을 확인해 주세요.' }
    'RollbackConnection' { 'AI 설정 복원에 실패했습니다. AI 앱을 닫고 담당자에게 백업 복원을 요청하세요.' }
    'Configure' { $Client + ' 설정 실패: CLI 버전·설정 쓰기 권한·마켓 경로를 확인해 주세요.' }
    default { '설치 묶음·경로·파일 접근 권한을 확인해 주세요.' }
  }
  # 직접 작성한 안전한 오류만 출력한다. CLI 원문·인증 정보는 출력하지 않는다.
  if ($_.Exception.Message.StartsWith('GSSETUP: ')) { $message = $_.Exception.Message.Substring(9) }
  [Console]::Out.WriteLine($message)
  exit 1
}
