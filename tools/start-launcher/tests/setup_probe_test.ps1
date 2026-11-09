$ErrorActionPreference = 'Stop'
$setup = Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Setup.psm1') -Force -PassThru
$readiness = Get-Module GSCode.Readiness -All | Select-Object -First 1
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
& $readiness {
  function script:Get-GSCodeWslState { throw 'The supplied WSL state must be reused' }
  function script:Test-GSCodeDesktopApp { return $true }
  function script:Test-GSCodeCheckCommand { return $true }
}
foreach ($state in @('ready','notReady','unsupported','unknown')) {
  $report = & $setup {
    param($State)
    $script:testState = $State; $script:wslCalls = 0
    function script:Get-GSCodeWslState {
      $script:wslCalls++
      return [pscustomobject]@{ state=$script:testState; version='2.6.1' }
    }
    function script:Get-GSCodeContainerRuntime { return [pscustomobject]@{installed=$true;running=$true} }
    function script:Update-GSCodeToolPath {}
    Get-GSCodeSetupReport
  } $state
  Equal (& $setup { $script:wslCalls }) 1
  Equal $report.wsl $state
  Equal $report.wslVersion '2.6.1'
  Equal $report.codexDesktop 'detected'
  Equal $report.claudeDesktop 'detected'
  Equal $report.dockerEngine 'running'
}
Write-Host 'PASS 설치 상태 보고서마다 WSL 조회 1회와 준비·미준비·미지원·조회 실패 상태 보존'
Equal (& $readiness { Get-GSCodeCheckWslStatus }) 'unknown'
Equal (& $readiness { Get-GSCodeCheckWslStatus ([pscustomobject]@{state='ready'}) }) 'detected'
Write-Host 'PASS 웹 설치 확인의 독립 조회·오류 처리와 전달된 WSL 결과 재사용'
