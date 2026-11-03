param(
  [Parameter(Mandatory)][ValidateSet('Inspect', 'Probe', 'ValidateTarget', 'ValidateRemoval', 'DownloadCodex', 'Configure', 'Record')][string]$Action,
  [string]$InstallRoot,
  [string]$ResultPath,
  [ValidateSet('codex', 'claude')][string]$Client,
  [string]$Clients
)
$ErrorActionPreference = 'Stop'
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Setup.psm1') -Force
  switch ($Action) {
    'Inspect' { Write-GSCodeSetupInspection $InstallRoot $ResultPath }
    'Probe' { Write-GSCodeSetupReport $ResultPath }
    'ValidateTarget' { $null = Assert-GSCodeSetupTarget (Split-Path -Parent $PSScriptRoot) $InstallRoot }
    'ValidateRemoval' { $null = Assert-GSCodeSetupTarget (Split-Path -Parent $PSScriptRoot) $InstallRoot -ForRemoval }
    'DownloadCodex' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1')
      $download = Get-GSCodeCodexInstaller ([IO.Path]::GetDirectoryName($ResultPath))
      [IO.File]::Copy($download, $ResultPath, $true)
      Remove-Item -LiteralPath $download -Force
    }
    'Configure' { Initialize-GSCodeSetupClient $InstallRoot $Client }
    'Record' { Write-GSCodeSetupRecord $InstallRoot $Clients }
  }
} catch {
  # NSIS는 종료 코드와 고정 안내만 표시한다. 외부 CLI 출력·인증 값은 설치 로그에 옮기지 않는다.
  Write-Error '선택한 작업을 완료하지 못했습니다. 설치 상태와 연결 설정을 확인해 주세요.'
  exit 1
}
