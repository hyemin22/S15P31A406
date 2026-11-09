Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-GSCodeWslPath {
  $system = if ([Environment]::Is64BitOperatingSystem -and -not [Environment]::Is64BitProcess) { 'Sysnative' } else { 'System32' }
  return Join-Path $env:WINDIR ($system + '/wsl.exe')
}

function Invoke-GSCodeWslCommand([string]$Arguments, [int]$TimeoutSeconds = 15) {
  if ($Arguments -match '^--(?:install|update)(?:\s|$)') {
    # Windows 기본 WSL 부트스트랩은 실제 콘솔이 필요하다. 출력 리다이렉션/CREATE_NO_WINDOW에서는 설치 전 종료할 수 있다.
    # 별도 콘솔을 숨겨 생성하고 종료 코드만 받는다. 버전 조회는 아래의 읽기 전용 캡처를 사용한다.
    $process = Start-Process -FilePath (Get-GSCodeWslPath) -ArgumentList $Arguments -WindowStyle Hidden -PassThru
    try {
      $null = $process.Handle
      if (-not $process.WaitForExit($TimeoutSeconds * 1000)) { return [pscustomobject]@{ code = 1; output = '' } }
      return [pscustomobject]@{ code = $process.ExitCode; output = '' }
    } finally { $process.Dispose() }
  }
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Get-GSCodeWslPath
  $start.Arguments = $Arguments
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.EnvironmentVariables['WSL_UTF8'] = '1'
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    # 설치·업데이트의 네트워크 다운로드 시간을 포함한다. 시간 초과는 재부팅으로 취급하지 않는다.
    if (-not $process.WaitForExit($TimeoutSeconds * 1000)) { $process.Kill(); throw 'WSL 작업 시간이 초과되었습니다.' }
    return [pscustomobject]@{ code = $process.ExitCode; output = $output.Result.Replace([string][char]0, '') }
  } finally { $process.Dispose() }
}

function Get-GSCodeWslFeature {
  $feature = Get-CimInstance Win32_OptionalFeature -Filter "Name = 'VirtualMachinePlatform'" -ErrorAction Stop
  if ($null -eq $feature) { return 'unknown' }
  if ($feature.InstallState -eq 1) { return 'enabled' }
  if ($feature.InstallState -eq 2) { return 'disabled' }
  return 'unknown'
}

function Get-GSCodeWslState {
  $state = [ordered]@{ state = 'notReady'; version = ''; feature = 'unknown' }
  if (-not [Environment]::Is64BitOperatingSystem) { $state.state = 'unsupported'; return [pscustomobject]$state }
  try {
    $state.feature = Get-GSCodeWslFeature
    if (Test-Path -LiteralPath (Get-GSCodeWslPath) -PathType Leaf) {
      $result = Invoke-GSCodeWslCommand '--version'
      # 출력의 언어와 무관하게 첫 번째 제품 버전만 읽는다. 배포판 설치 여부는 요구하지 않는다.
      $firstLine = @($result.output -split '\r?\n' | Where-Object { $_.Trim() } | Select-Object -First 1) -join ''
      if ($result.code -eq 0 -and $firstLine -match '^[^\r\n\d]*([0-9]+\.[0-9]+\.[0-9]+)(?:\.[0-9]+)?') {
        $state.version = $Matches[1]
        if ([version]$state.version -ge [version]'2.1.5' -and $state.feature -eq 'enabled') { $state.state = 'ready' }
      }
    }
  } catch { $state.state = 'unknown' }
  return [pscustomobject]$state
}

function Invoke-GSCodeWslWorker {
  $mutex = New-Object Threading.Mutex($false, 'Global\GSCode.WslPreparation')
  $owned = $false
  try {
    try { $owned = $mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $owned = $true }
    if (-not $owned) { return 1618 }
    return Invoke-GSCodeWslWorkerCore
  } finally {
    if ($owned) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
  }
}

function Invoke-GSCodeWslWorkerCore {
  # 이 함수만 관리자 권한으로 실행한다. 사용자 AI 설정·GSCode 등록은 여기서 변경하지 않는다.
  $feature = Get-WindowsOptionalFeature -Online -FeatureName VirtualMachinePlatform -ErrorAction Stop
  if ([string]$feature.State -eq 'EnablePending') { return 3010 }
  $featureWasEnabled = [string]$feature.State -eq 'Enabled'
  $state = Get-GSCodeWslState
  if ($state.state -eq 'ready') { return 0 }
  if (-not $featureWasEnabled -or -not $state.version) {
    $install = Invoke-GSCodeWslCommand '--install --no-distribution --web-download' 1200
    if ($install.code -eq 3010) { return 3010 }
    if ($install.code -ne 0) { return 1 }
    $feature = Get-WindowsOptionalFeature -Online -FeatureName VirtualMachinePlatform -ErrorAction Stop
    # 기능을 켠 실행에서는 CLI 종료 코드가 0이어도 재부팅 후 다시 확인한다.
    if ([string]$feature.State -eq 'EnablePending' -or (-not $featureWasEnabled -and [string]$feature.State -eq 'Enabled')) { return 3010 }
    if ([string]$feature.State -ne 'Enabled') { return 1 }
  }
  $state = Get-GSCodeWslState
  if ($state.state -ne 'ready') {
    $update = Invoke-GSCodeWslCommand '--update --web-download' 1200
    if ($update.code -eq 3010) { return 3010 }
    if ($update.code -ne 0) { return 1 }
  }
  if ((Get-GSCodeWslState).state -eq 'ready') { return 0 }
  return 1
}

function Invoke-GSCodeWslElevation {
  $script = Join-Path $PSScriptRoot 'Prepare-Wsl.ps1'
  $powershell = Join-Path $PSHOME 'powershell.exe'
  try {
    # 별도 창을 숨기되 UAC 동의는 Windows가 표시한다. 인수는 묶음 내부의 고정 스크립트뿐이다.
    $process = Start-Process -FilePath $powershell -Verb RunAs -WindowStyle Hidden -ArgumentList ('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $script + '"') -PassThru
    try {
      $null = $process.Handle
      # 외부에서 설치 프로세스를 강제 종료하지 않는다. 시간 초과 시 중복 실행 대신 재시도를 안내한다.
      if (-not $process.WaitForExit(2700000)) { return 1 }
      return $process.ExitCode
    } finally { $process.Dispose() }
  } catch {
    # Start-Process는 Win32Exception을 InvalidOperationException으로 감싸기도 한다.
    $failure = $_.Exception
    while ($null -ne $failure) {
      if ($failure -is [ComponentModel.Win32Exception] -and $failure.NativeErrorCode -eq 1223) { return 1223 }
      $failure = $failure.InnerException
    }
    throw
  }
}

function Initialize-GSCodeWsl {
  $state = Get-GSCodeWslState
  if ($state.state -eq 'unknown') {
    # 재시작 직후 Windows 기능 조회 공급자가 준비 중인 경우를 짧게 재확인한다.
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while ($state.state -eq 'unknown' -and [DateTime]::UtcNow -lt $deadline) {
      Start-Sleep -Milliseconds 250
      $state = Get-GSCodeWslState
    }
  }
  if ($state.state -eq 'ready') { return 0 }
  if ($state.state -eq 'unsupported') { return 1633 }
  if ($state.state -eq 'unknown') { return 1 }
  $result = Invoke-GSCodeWslElevation
  if ($result -ne 0) { return $result }
  if ((Get-GSCodeWslState).state -ne 'ready') { return 1 }
  return 0
}

Export-ModuleMember -Function Get-GSCodeWslState, Initialize-GSCodeWsl, Invoke-GSCodeWslWorker
