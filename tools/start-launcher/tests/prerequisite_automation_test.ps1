$ErrorActionPreference = 'Stop'
$path = Join-Path $PSScriptRoot '../windows/GSCode.Prerequisites.psm1'
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }

foreach ($scenario in @('ready', 'appears', 'timeout')) {
  $module = Import-Module $path -Force -PassThru
  $result = & $module {
    param($Scenario)
    $script:scenario = $Scenario; $script:probes = 0; $script:opened = 0; $script:sleeps = 0
    $script:clock = [pscustomobject]@{ Elapsed = [pscustomobject]@{ TotalSeconds = 0 } }
    function script:Get-Command {
      param($Name, $ErrorAction)
      if ($Name -ne 'winget') { throw 'Unexpected command probe' }
      $script:probes++
      if ($script:scenario -eq 'ready' -or ($script:scenario -eq 'appears' -and $script:probes -ge 3)) { return [pscustomobject]@{ Source = 'fixture-winget.exe' } }
    }
    function script:Start-Process { param($FilePath); if ($FilePath -ne 'https://aka.ms/getwinget') { throw 'Unexpected bootstrap URL' }; $script:opened++ }
    function script:Update-GSCodeToolPath {}
    function script:New-GSCodePrerequisiteTimer { return $script:clock }
    function script:Start-Sleep { param($Seconds); $script:sleeps++; $script:clock.Elapsed.TotalSeconds += 150 }
    function script:Read-Host { throw 'Must not require an Enter acknowledgement' }
    $failed = $false; $source = ''
    try { $source = (Get-GSCodeWinget).Source } catch { $failed = $true }
    [pscustomobject]@{ failed = $failed; source = $source; opened = $script:opened; sleeps = $script:sleeps }
  } $scenario
  Equal $result.failed ($scenario -eq 'timeout')
  Equal $result.opened $(if ($scenario -eq 'ready') { 0 } else { 1 })
  Equal $result.sleeps $(if ($scenario -eq 'ready') { 0 } else { 2 })
  Equal $result.source $(if ($scenario -eq 'timeout') { '' } else { 'fixture-winget.exe' })
  Write-Host ('PASS WinGet 자동 재탐지·Enter 입력 생략·제한 시간: ' + $scenario)
}

foreach ($scenario in @('ready', 'starting', 'timeout')) {
  $module = Import-Module $path -Force -PassThru
  $result = & $module {
    param($Scenario)
    $script:scenario = $Scenario; $script:probes = 0; $script:starts = 0; $script:sleeps = 0
    $script:clock = [pscustomobject]@{ Elapsed = [pscustomobject]@{ TotalSeconds = 0 } }
    function script:Get-GSCodeDockerState {
      $script:probes++
      [pscustomobject]@{ installed = $true; running = ($script:scenario -eq 'ready' -or ($script:scenario -eq 'starting' -and $script:probes -ge 4)) }
    }
    function script:Start-GSCodeDockerDesktop { $script:starts++ }
    function script:New-GSCodePrerequisiteTimer { return $script:clock }
    function script:Start-Sleep { param($Seconds); $script:sleeps++; $script:clock.Elapsed.TotalSeconds += $(if ($script:scenario -eq 'timeout') { 150 } else { 10 }) }
    function script:Invoke-GSCodeDockerInstall { throw 'Already installed Docker must be reused' }
    function script:Read-Host { throw 'Must not require an acknowledgement' }
    function script:Stop-Process { throw 'Must not kill Docker or user processes' }
    $failed = $false
    try { Initialize-GSCodeDocker } catch { $failed = $true }
    [pscustomobject]@{ failed = $failed; starts = $script:starts; sleeps = $script:sleeps }
  } $scenario
  Equal $result.failed ($scenario -eq 'timeout')
  Equal $result.starts $(if ($scenario -eq 'ready') { 0 } else { 1 })
  Equal $result.sleeps $(switch ($scenario) { 'ready' { 0 }; 'starting' { 3 }; 'timeout' { 2 } })
  Write-Host ('PASS Docker 준비 완료 자동 진행·실행 재사용·시간 초과: ' + $scenario)
}
