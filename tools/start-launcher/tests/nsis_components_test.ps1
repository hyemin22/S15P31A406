param([Parameter(Mandatory)][string]$FixturePath, [ValidateSet('components-probe-failure','components-probe-empty','components-probe-partial','timeout')][string]$OnlyFailure)
$ErrorActionPreference = 'Stop'
$fixture = [IO.Path]::GetFullPath($FixturePath)
$temporaryRoot = [IO.Path]::GetTempPath().TrimEnd('\') + '\'
if (-not $fixture.StartsWith($temporaryRoot, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($fixture) -notmatch '^gscode-nsis-test-[a-f0-9]{32}$') { throw 'Use only the fixture printed by nsis_test.ps1' }
$exe = Join-Path $fixture 'GSCode-Setup-Fixture.exe'
$target = Join-Path $fixture 'installed'
$actions = Join-Path $fixture 'actions.log'
if (-not (Test-Path -LiteralPath $exe)) { throw 'Native test fixture is missing' }
# 기존 UI 검사의 Win32 도우미만 공유한다. 해당 검사의 시나리오는 실행하지 않는다.
$uiSource = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'nsis_ui_test.ps1'))
$helper = [regex]::Match($uiSource, "(?s)Add-Type -TypeDefinition @'\r?\n(.*?)\r?\n'@")
if (-not $helper.Success) { throw 'Fixture UI helper missing' }
Add-Type -TypeDefinition $helper.Groups[1].Value
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class GSCodeProbeTestUi {
  [DllImport("user32.dll")] static extern IntPtr SendMessageTimeout(IntPtr window, uint message, IntPtr wParam, IntPtr lParam, uint flags, uint timeout, out IntPtr result);
  public static bool Responds(IntPtr window) { IntPtr result; return SendMessageTimeout(window, 0, IntPtr.Zero, IntPtr.Zero, 2, 200, out result) != IntPtr.Zero; }
}
'@
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Read-Actions {
  # 설치 자식 프로세스의 로그 추가와 조회가 경쟁해 테스트 자체가 실패하지 않게 한다.
  $stream = [IO.File]::Open($actions, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
  $reader = [IO.StreamReader]::new($stream)
  try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
}
function Wait-Ui([scriptblock]$Condition) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($timer.ElapsedMilliseconds -lt 30000) {
    if (& $Condition) { return }
    Start-Sleep -Milliseconds 25
  }
  throw 'Component fixture UI timed out'
}
function Start-Fixture([int]$Delay = 3000, [string]$Failure = '', [switch]$Silent) {
  [IO.File]::WriteAllText($actions, '')
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $exe
  $start.Arguments = $(if ($Silent) { '/S ' } else { '' }) + '/D=' + $target
  $start.UseShellExecute = $false
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_FAIL'] = $Failure
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_LOG'] = $actions
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_PROBE_DELAY_MS'] = [string]$Delay
  return [Diagnostics.Process]::Start($start)
}
function Wait-Page($Process, [string]$Text) {
  try {
    Wait-Ui {
      if ($Process.HasExited) { throw ('Fixture exited before page: ' + $Text + '; exit=' + $Process.ExitCode) }
      $window = [GSCodeNsisTestUi]::Window($Process.Id)
      $window -ne [IntPtr]::Zero -and [GSCodeNsisTestUi]::Contents($window).Contains($Text)
    }
  } catch {
    $window = [GSCodeNsisTestUi]::Window($Process.Id)
    if ($window -ne [IntPtr]::Zero) {
      Write-Host ([GSCodeNsisTestUi]::Contents($window))
      Write-Host ([GSCodeNsisTestUi]::Contents([GSCodeNsisTestUi]::GetLastActivePopup($window)))
    }
    Write-Host ((Read-Actions))
    throw
  }
  return [GSCodeNsisTestUi]::Window($Process.Id)
}
function Stop-Fixture($Process) {
  try { if (-not $Process.HasExited) { $Process.Kill(); $null = $Process.WaitForExit(5000) } } finally { $Process.Dispose() }
}
function Next-ToComponents($Process, $Window) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($Window, 1))
  $window = Wait-Page $Process '구성 요소 선택'
  if ($timer.ElapsedMilliseconds -ge 1000) { throw ('Component page blocked for ' + $timer.ElapsedMilliseconds + ' ms') }
  Equal ([GSCodeProbeTestUi]::Responds($window)) $true
  Equal ([regex]::Matches((Read-Actions), '(?m)^Probe\r?$').Count) 0
  Write-Host ('PASS 구성 요소 화면 표시: ' + $timer.ElapsedMilliseconds + ' ms; 시스템 조회 대기 없음')
  return $window
}

$process = Start-Fixture -Delay 0 -Silent
try {
  if (-not $process.WaitForExit(60000)) { throw 'Fixture setup timed out' }
  Equal $process.ExitCode 0
} finally { Stop-Fixture $process }

if (-not $OnlyFailure) {
$process = Start-Fixture
try {
  $window = Wait-Page $process '복구·업데이트 (권장)'
  $window = Next-ToComponents $process $window
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 3))
  $window = Wait-Page $process '복구·업데이트 (권장)'
  $window = Next-ToComponents $process $window
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  Wait-Ui { (Read-Actions).Contains('Probe') }
  Equal ([GSCodeProbeTestUi]::Responds($window)) $true
  Equal ((Read-Actions).Contains('Configure')) $false
  $window = Wait-Page $process '마침'
  Equal ((Read-Actions).Contains('Configure')) $true
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  if (-not $process.WaitForExit(5000)) { throw 'Completed fixture did not exit' }
  Equal $process.ExitCode 0
  Write-Host 'PASS 뒤로 이동·재진입과 느린 설치 전 조회 중 창 응답·조회 후 설치 완료'
} finally { Stop-Fixture $process }

}
foreach ($failure in $(if ($OnlyFailure) { @($OnlyFailure) } else { @('components-probe-failure','components-probe-empty','components-probe-partial','timeout') })) {
  $delay = if ($failure -eq 'timeout') { 12000 } else { 250 }
  $recordHash = (Get-FileHash -LiteralPath (Join-Path $target 'installation.json')).Hash
  $process = Start-Fixture -Delay $delay -Failure $failure
  try {
    $window = Wait-Page $process '복구·업데이트 (권장)'
    $window = Next-ToComponents $process $window
    [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
    $window = Wait-Page $process 'GSCode 설치 실패'
    Equal ([GSCodeNsisTestUi]::GetLastActivePopup($window)) $window
    Equal ([GSCodeNsisTestUi]::Contents($window).Contains('프로그램 설치 상태를 확인하지 못했습니다.')) $true
    Equal ([GSCodeProbeTestUi]::Responds($window)) $true
    Equal ((Read-Actions).Contains('Configure')) $false
    Equal ((Read-Actions).Contains('BeginConnection')) $false
    [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 2))
    if (-not $process.WaitForExit(5000)) { throw 'Failure page did not close' }
    Equal $process.ExitCode 1
    Equal (Get-FileHash -LiteralPath (Join-Path $target 'installation.json')).Hash $recordHash
  } finally { Stop-Fixture $process }
  # 무인 실행도 같은 실패 종료 코드와 설정 보존 계약을 지킨다.
  $process = Start-Fixture -Delay $delay -Failure $failure -Silent
  try {
    if (-not $process.WaitForExit(30000)) { throw 'Silent failure fixture timed out' }
    Equal $process.ExitCode 1
    Equal ((Read-Actions).Contains('Configure')) $false
    Equal ((Read-Actions).Contains('BeginConnection')) $false
    Equal (Get-FileHash -LiteralPath (Join-Path $target 'installation.json')).Hash $recordHash
    Write-Host ('PASS 조회 실패·누락·시간 초과에서 설정 변경 전 중단: ' + $failure)
  } finally { Stop-Fixture $process }
}
Write-Host 'Component responsiveness scenarios passed'
