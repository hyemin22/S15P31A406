$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Import-Module (Join-Path $root 'windows/GSCode.Wsl.psm1') -Force
$wsl = Get-Module GSCode.Wsl
$elevation = & $wsl { (Get-Command Invoke-GSCodeWslElevation).ScriptBlock }
function Assert-Equal($Actual, $Expected) { if ($Actual -ne $Expected) { throw "Expected [$Expected], got [$Actual]" } }

& $wsl {
  $script:testVersion = '2.6.1.0'; $script:testFeature = 'enabled'; $script:testCode = 0
  $script:commands = @(); $script:elevation = 0; $script:elevatedCalls = 0
  $script:featureState = 'Enabled'; $script:afterInstallFeature = 'Enabled'
  $script:installCode = 0; $script:updateCode = 0
  function script:Get-GSCodeWslPath { return (Join-Path $PSHOME 'powershell.exe') }
  function script:Get-GSCodeWslFeature { return $script:testFeature }
  function script:Invoke-GSCodeWslCommand($Arguments, $TimeoutSeconds) {
    $script:commands += $Arguments
    if ($Arguments -like '--install *') {
      $script:testVersion = '2.6.1.0'; $script:testFeature = 'enabled'; $script:featureState = $script:afterInstallFeature
      return [pscustomobject]@{code=$script:installCode;output=''}
    }
    if ($Arguments -like '--update *') {
      $script:testVersion = '2.6.1.0'
      return [pscustomobject]@{code=$script:updateCode;output=''}
    }
    return [pscustomobject]@{code=$script:testCode;output=('WSL 버전: ' + $script:testVersion + "`n커널 버전: 6.6.0")}
  }
  function script:Invoke-GSCodeWslElevation { $script:elevatedCalls++; return $script:elevation }
  function script:Get-WindowsOptionalFeature { return [pscustomobject]@{State=$script:featureState} }
}
Assert-Equal ((Get-GSCodeWslState).state) 'ready'
Assert-Equal ((Get-GSCodeWslState).version) '2.6.1'
Assert-Equal (Initialize-GSCodeWsl) 0
Assert-Equal (& $wsl { $script:elevatedCalls }) 0
Write-Host 'PASS 설치된 WSL 버전 재사용·UAC 생략·배포판 불필요'

& $wsl { $script:testVersion = '2.0.9.0'; $script:elevation = 1223 }
Assert-Equal ((Get-GSCodeWslState).state) 'notReady'
Assert-Equal (Initialize-GSCodeWsl) 1223
& $wsl { $script:elevation = 3010 }
Assert-Equal (Initialize-GSCodeWsl) 3010
& $wsl { $script:elevation = 1 }
Assert-Equal (Initialize-GSCodeWsl) 1
& $wsl { $script:elevation = 0 }
Assert-Equal (Initialize-GSCodeWsl) 1
Write-Host 'PASS 구버전·권한 취소·재부팅·실패·설치 후 재검증'

& $wsl { $script:commands = @(); $script:testVersion = '2.0.9.0' }
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 0
Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -like '--update *' }).Count }) 1
Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -like '--install *' }).Count }) 0
Write-Host 'PASS 기존 WSL 업데이트 시 배포판 설치 명령 생략'

& $wsl { $script:commands = @(); $script:featureState = 'Disabled'; $script:testFeature = 'disabled'; $script:testVersion = '' }
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 3010
Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -eq '--install --no-distribution --web-download' }).Count }) 1
& $wsl { $script:commands = @(); $script:featureState = 'EnablePending' }
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 3010
Assert-Equal (& $wsl { $script:commands.Count }) 0
& $wsl { $script:featureState = 'Enabled'; $script:testFeature = 'enabled' }
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 0
Write-Host 'PASS 신규 기능 설치·재부팅 보류·재실행 후 재사용'

foreach ($code in @(1, 3010)) {
  & $wsl {
    param($Code)
    $script:commands = @(); $script:featureState = 'Disabled'
    $script:testFeature = 'disabled'; $script:testVersion = ''; $script:installCode = $Code
  } $code
  Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) $code
  Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -like '--install *' }).Count }) 1
  Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -like '--update *' }).Count }) 0
}
& $wsl {
  $script:commands = @(); $script:featureState = 'Enabled'
  $script:testFeature = 'enabled'; $script:testVersion = ''; $script:installCode = 0
}
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 0
Assert-Equal (& $wsl { @($script:commands | Where-Object { $_ -eq '--install --no-distribution --web-download' }).Count }) 1
Write-Host 'PASS WSL 미설치의 설치 실패·재부팅 반환은 업데이트를 실행하지 않고 재실행 성공'

& $wsl { $script:testVersion = '2.0.9.0'; $script:updateCode = 1 }
Assert-Equal (& $wsl { Invoke-GSCodeWslWorkerCore }) 1
& $wsl { function script:Get-GSCodeWslFeature { throw 'probe failure' }; $script:elevatedCalls = 0 }
Assert-Equal ((Get-GSCodeWslState).state) 'unknown'
Assert-Equal (Initialize-GSCodeWsl) 1
Assert-Equal (& $wsl { $script:elevatedCalls }) 0
Write-Host 'PASS 다운로드·상태 조회 실패를 성공/재부팅으로 오인하지 않음'

& $wsl {
  $script:startupQueries = 0; $script:elevatedCalls = 0
  function script:Get-GSCodeWslState {
    $script:startupQueries++
    if ($script:startupQueries -eq 1) { return [pscustomobject]@{state='unknown'} }
    return [pscustomobject]@{state='ready';version='2.6.1';feature='enabled'}
  }
}
Assert-Equal (Initialize-GSCodeWsl) 0
Assert-Equal (& $wsl { $script:startupQueries }) 2
Assert-Equal (& $wsl { $script:elevatedCalls }) 0
Write-Host 'PASS 재시작 직후 일시적인 조회 실패는 재확인하고 설치·UAC를 반복하지 않음'

# 별도 프로세스가 잡은 시스템 잠금과 경쟁시켜 실제 관리자 설치 함수 진입을 막는다.
$signal = Join-Path $env:TEMP ('gscode-wsl-lock-' + [Guid]::NewGuid().ToString('N'))
$job = Start-Job -ArgumentList $signal -ScriptBlock {
  param($Signal)
  $lock = New-Object Threading.Mutex($false, 'Global\GSCode.WslPreparation')
  $owned = $false
  try {
    $owned = $lock.WaitOne(0)
    if (-not $owned) { throw 'WSL setup is already running outside the test' }
    [IO.File]::WriteAllText($Signal, 'held')
    Start-Sleep -Seconds 20
  } finally { if ($owned) { $lock.ReleaseMutex() }; $lock.Dispose() }
}
try {
  $deadline = [DateTime]::UtcNow.AddSeconds(10)
  while (-not (Test-Path -LiteralPath $signal) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
  if (-not (Test-Path -LiteralPath $signal)) { throw 'Test lock was not acquired' }
  Assert-Equal (Invoke-GSCodeWslWorker) 1618
} finally {
  Stop-Job $job
  Remove-Job $job
  if (Test-Path -LiteralPath $signal) { Remove-Item -LiteralPath $signal }
}
Write-Host 'PASS 동시에 실행한 WSL 준비 작업은 시스템 잠금으로 차단'

Assert-Equal (& $wsl {
  param($Elevation)
  function script:Start-Process { throw [InvalidOperationException]::new('cancelled', [ComponentModel.Win32Exception]::new(1223)) }
  & $Elevation
} $elevation) 1223
Write-Host 'PASS Start-Process가 감싼 실제 UAC 취소 오류를 1223으로 변환'

Import-Module (Join-Path $root 'windows/GSCode.ContainerRuntime.psm1') -Force
$docker = Get-Module GSCode.ContainerRuntime
& $docker {
  $script:desktop = Join-Path $env:TEMP 'Docker Desktop.exe'
  $script:osType = 'linux'; $script:kernel = '6.18.54.1-microsoft-standard-WSL2'
  $script:wslEnabled = $true
  $script:probes = @()
  function script:Get-GSCodeDockerDesktopPath { return $script:desktop }
  function script:Test-Path { return $true }
  function script:Test-GSCodeDockerWslBackend { return $script:wslEnabled }
  function script:Invoke-GSCodeContainerProbe($File, $Arguments) {
    $script:probes += $Arguments
    if ($Arguments -like '*info*') { return ($script:osType + '|' + $script:kernel) }
    throw 'Docker 준비 확인에서 WSL 배포판 목록을 조회하지 않아야 한다'
  }
}
Assert-Equal ((Get-GSCodeContainerRuntime).running) $true
Assert-Equal (& $docker { $script:probes[0] }) '--host npipe:////./pipe/dockerDesktopLinuxEngine info --format "{{.OSType}}|{{.KernelVersion}}"'
Assert-Equal (& $docker { $script:probes.Count }) 1
Write-Host 'PASS WSL 목록이 비어도 로컬 엔진의 실제 WSL2 커널로 준비 상태 확인'
& $docker { $script:wslEnabled = $false }
Assert-Equal ((Get-GSCodeContainerRuntime).running) $false
& $docker { $script:wslEnabled = $true }
& $docker { $script:kernel = '6.6.0-linuxkit' }
Assert-Equal ((Get-GSCodeContainerRuntime).running) $false
& $docker { $script:kernel = '6.6.0-microsoft-standard' }
Assert-Equal ((Get-GSCodeContainerRuntime).running) $false
& $docker { $script:kernel = '' }
Assert-Equal ((Get-GSCodeContainerRuntime).running) $false
& $docker { $script:kernel = '6.18.54.1-microsoft-standard-WSL2' }
& $docker { $script:osType = 'windows'; $script:probes = @() }
Assert-Equal ((Get-GSCodeContainerRuntime).running) $false
Assert-Equal (& $docker { $script:probes.Count }) 1
& $docker { $script:desktop = '' }
Assert-Equal ((Get-GSCodeContainerRuntime).installed) $false
Write-Host 'PASS 로컬 Desktop 전용 endpoint·WSL2 Linux 엔진만 통과'
