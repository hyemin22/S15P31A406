param(
  [Parameter(Mandatory)][ValidateSet('Inspect', 'Probe', 'ProbeDocker', 'ProbeWinget', 'Preflight', 'PrepareWsl', 'StartDocker', 'ValidateTarget', 'ValidateRemoval', 'Configure', 'Record', 'ConnectionPlan', 'BeginConnection', 'RollbackConnection', 'StageResume', 'ReadResume', 'ClearResume', 'LoadGitIdentity', 'ConfigureGitIdentity')][string]$Action,
  [string]$InstallRoot,
  [string]$ResultPath,
  [string]$ConnectionPath,
  [ValidateSet('codex', 'claude')][string]$Client,
  [string]$Clients,
  [string]$Transaction,
  [string]$SetupExe,
  [string]$ResumeRoot,
  [string]$ShortcutPath,
  [string]$IdentityCache,
  [switch]$AllowConnectionChange
)
$ErrorActionPreference = 'Stop'
$preflightStage = '설치 파일'
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Setup.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupConnection.psm1')
  switch ($Action) {
    'Preflight' {
      $sourceRoot = Split-Path -Parent $PSScriptRoot
      $preflightStage = '프로그램 상태'
      Write-GSCodeSetupReport $ResultPath
      $preflightStage = '기존 AI 연결'
      $plan = Get-GSCodeSetupConnection $sourceRoot $InstallRoot $Clients
      Write-GSCodeSetupConnection $sourceRoot $InstallRoot $Clients $ConnectionPath -Plan $plan
      $preflightStage = '설치 파일·위치'
      $null = Assert-GSCodeSetupTarget $sourceRoot $InstallRoot -AllowConnectionChange:($plan.changes.Count -gt 0)
      $preflightStage = '로그인 정보'
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
      Save-GSCodeInstallerGitIdentity $sourceRoot $SetupExe $InstallRoot $IdentityCache
    }
    'LoadGitIdentity' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
      Save-GSCodeInstallerGitIdentity (Split-Path -Parent $PSScriptRoot) $SetupExe $InstallRoot $IdentityCache
    }
    'ConfigureGitIdentity' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
      Set-GSCodeInstalledGitIdentity $InstallRoot $IdentityCache
    }
    'ProbeDocker' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.ContainerRuntime.psm1')
      $state = Get-GSCodeContainerRuntime
      [IO.File]::WriteAllLines($ResultPath, @('[docker]', ('running=' + [int]$state.running)), [Text.Encoding]::Unicode)
    }
    'ProbeWinget' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1')
      Update-GSCodeToolPath
      $command = Get-Command winget -CommandType Application -ErrorAction SilentlyContinue
      $path = if ($command) { $command.Source } else { '' }
      [IO.File]::WriteAllLines($ResultPath, @('[winget]', ('path=' + $path)), [Text.Encoding]::Unicode)
    }
    'StageResume' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupResume.psm1')
      Save-GSCodeSetupResume $SetupExe $InstallRoot $Clients $ResumeRoot $ResultPath -ShortcutPath $ShortcutPath
    }
    'ReadResume' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupResume.psm1')
      Read-GSCodeSetupResume $SetupExe $ResumeRoot $ResultPath
    }
    'ClearResume' {
      Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupResume.psm1')
      Remove-GSCodeSetupResume $ResumeRoot -ShortcutPath $ShortcutPath
    }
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
    'Preflight' { $preflightStage + ' 확인에 실패했습니다. 설치 파일을 다시 받아 실행하고 해당 단계의 설정·접근 권한을 확인해 주세요.' }
    'LoadGitIdentity' { '로그인 정보를 받지 못했습니다. 포털에서 설치 파일을 다시 받아 바로 실행해 주세요.' }
    'ConfigureGitIdentity' { 'Git 작성자 정보를 저장하지 못했습니다. 설치 위치의 쓰기 권한을 확인해 주세요.' }
    'ProbeDocker' { 'Docker 엔진 상태를 확인하지 못했습니다. Docker 실행 상태를 확인해 주세요.' }
    'ProbeWinget' { 'Windows 앱 설치 관리자의 준비 상태를 확인하지 못했습니다.' }
    'StageResume' { '설치 재개 파일을 보관하지 못했습니다. 저장 공간·쓰기 권한을 확인해 주세요.' }
    'ReadResume' { '설치 재개 정보를 읽지 못했습니다. 내려받은 설치 파일을 다시 실행해 주세요.' }
    'ClearResume' { '설치 재개 정보를 정리하지 못했습니다.' }
    'ConnectionPlan' { '기존 AI 연결을 읽지 못했습니다. 설정 형식·접근 권한을 확인해 주세요.' }
    'BeginConnection' { 'AI 연결 백업에 실패했습니다. 디스크 공간·설정 접근 권한을 확인해 주세요.' }
    'RollbackConnection' { 'AI 설정 복원에 실패했습니다. AI 앱을 닫고 담당자에게 백업 복원을 요청하세요.' }
    'Configure' { $Client + ' 앱 연결 설정 실패: 설정 쓰기 권한·설정 형식·GSCode 마켓 경로를 확인해 주세요.' }
    default { '설치 묶음·경로·파일 접근 권한을 확인해 주세요.' }
  }
  # 직접 작성한 안전한 오류만 출력한다. CLI 원문·인증 정보는 출력하지 않는다.
  if ($_.Exception.Message.StartsWith('GSSETUP: ')) { $message = $_.Exception.Message.Substring(9) }
  elseif ($Action -eq 'BeginConnection') {
    # 파일 내용·경로·인증 값 없이 잠금/권한/형식 오류를 구분할 근거만 남긴다.
    $cause = $_.Exception.GetBaseException()
    $message += ' (진단 코드: BACKUP-' + $cause.HResult.ToString('X8') + ')'
  }
  [Console]::Out.WriteLine($message)
  exit 1
}
