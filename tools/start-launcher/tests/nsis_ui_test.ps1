param([Parameter(Mandatory)][string]$FixturePath)
$ErrorActionPreference = 'Stop'
$fixture = [IO.Path]::GetFullPath($FixturePath)
$temporaryRoot = [IO.Path]::GetTempPath().TrimEnd('\') + '\'
if (-not $fixture.StartsWith($temporaryRoot, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($fixture) -notmatch '^gscode-nsis-test-[a-f0-9]{32}$') { throw 'Use only the fixture printed by nsis_test.ps1' }
$exe = Join-Path $fixture 'GSCode-Setup-Fixture.exe'
$target = Join-Path $fixture 'installed'
if (-not (Test-Path -LiteralPath $exe)) { throw 'Native test fixture is missing' }

# 이 테스트가 시작한 fixture 프로세스의 컨트롤만 조작한다.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class GSCodeNsisTestUi {
  public delegate bool EnumProc(IntPtr window, IntPtr parameter);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc callback, IntPtr parameter);
  [DllImport("user32.dll")] static extern bool EnumChildWindows(IntPtr parent, EnumProc callback, IntPtr parameter);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr window, out uint processId);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int GetWindowText(IntPtr window, StringBuilder text, int length);
  [DllImport("user32.dll")] public static extern IntPtr GetDlgItem(IntPtr window, int id);
  [DllImport("user32.dll")] public static extern bool IsWindowEnabled(IntPtr window);
  [DllImport("user32.dll")] public static extern IntPtr GetLastActivePopup(IntPtr window);
  [DllImport("user32.dll")] public static extern IntPtr SendMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);
  [DllImport("user32.dll")] static extern bool PostMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);
  public static IntPtr Window(int processId) {
    IntPtr found = IntPtr.Zero;
    EnumWindows((window, parameter) => {
      uint id; GetWindowThreadProcessId(window, out id);
      if (id == processId && GetDlgItem(window, 1) != IntPtr.Zero) { found = window; return false; }
      return true;
    }, IntPtr.Zero);
    return found;
  }
  static string Text(IntPtr window) { var text = new StringBuilder(4096); GetWindowText(window, text, text.Capacity); return text.ToString(); }
  public static string Contents(IntPtr window) {
    var text = new StringBuilder();
    EnumChildWindows(window, (child, parameter) => { text.AppendLine(Text(child)); return true; }, IntPtr.Zero);
    return text.ToString();
  }
  public static IntPtr Control(IntPtr window, string label) {
    IntPtr found = IntPtr.Zero;
    EnumChildWindows(window, (child, parameter) => { if (Text(child) == label) { found = child; return false; } return true; }, IntPtr.Zero);
    return found;
  }
  public static void Click(IntPtr control) {
    if (control == IntPtr.Zero) throw new Exception("Missing fixture control");
    PostMessage(control, 0x00F5, IntPtr.Zero, IntPtr.Zero);
  }
  public static bool Checked(IntPtr control) { return SendMessage(control, 0x00F0, IntPtr.Zero, IntPtr.Zero).ToInt64() == 1; }
}
'@
function Assert-Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Wait-Ui([scriptblock]$Condition) {
  $deadline = [DateTime]::UtcNow.AddSeconds(25)
  do {
    if (& $Condition) { return }
    Start-Sleep -Milliseconds 100
  } while ([DateTime]::UtcNow -lt $deadline)
  throw 'Fixture UI condition timed out'
}
function Start-Fixture([switch]$Silent) {
  [IO.File]::WriteAllText((Join-Path $fixture 'actions.log'), '')
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $exe
  $start.Arguments = $(if ($Silent) { '/S ' } else { '' }) + '/D=' + $target
  $start.UseShellExecute = $false
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_FAIL'] = ''
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_LOG'] = Join-Path $fixture 'actions.log'
  return [Diagnostics.Process]::Start($start)
}
function Wait-Page($Process, [string]$Text) {
  Wait-Ui {
    $window = [GSCodeNsisTestUi]::Window($Process.Id)
    $window -ne [IntPtr]::Zero -and [GSCodeNsisTestUi]::Contents($window).Contains($Text)
  }
  return [GSCodeNsisTestUi]::Window($Process.Id)
}
function Stop-Fixture($Process) {
  try { if (-not $Process.HasExited) { $Process.Kill(); $null = $Process.WaitForExit(5000) } } finally { $Process.Dispose() }
}
$process = Start-Fixture
try {
  $window = Wait-Page $process '구성 요소 선택'
  Assert-Equal ([GSCodeNsisTestUi]::Contents($window).Contains('복구·업데이트 (권장)')) $false
  Write-Host 'PASS 실제 화면: 자동 확인 후 신규 설치는 항목 선택으로 이동'
} finally { Stop-Fixture $process }

$process = Start-Fixture -Silent
try {
  if (-not $process.WaitForExit(60000)) { throw 'Silent fixture timed out' }
  Assert-Equal $process.ExitCode 0
} finally { Stop-Fixture $process }
$process = Start-Fixture
try {
  $window = Wait-Page $process '복구·업데이트 (권장)'
  Assert-Equal ([GSCodeNsisTestUi]::Checked([GSCodeNsisTestUi]::Control($window, '복구·업데이트 (권장)'))) $true
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  Wait-Ui { [GSCodeNsisTestUi]::Contents($window).Contains('구성 요소 선택') }
  Write-Host 'PASS 실제 화면: 기존 설치는 복구 기본 선택 후 항목 선택으로 이동'
} finally { Stop-Fixture $process }

# 실제 사용자가 만난 이전 ZIP 설치의 제거 목록 누락 상태를 UI에서도 확인한다.
$fixtureId = [IO.Path]::GetFileName($fixture).Substring('gscode-nsis-test-'.Length)
[Microsoft.Win32.Registry]::CurrentUser.DeleteSubKeyTree(('Software\GSCodeInstallerTests\' + $fixtureId + '\Uninstall'), $false)
$process = Start-Fixture
try {
  $window = Wait-Page $process 'GSCode 시작 도우미 제거'
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::Control($window, 'GSCode 시작 도우미 제거'))
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  Wait-Ui { [GSCodeNsisTestUi]::GetLastActivePopup($window) -ne $window }
  $confirmation = [GSCodeNsisTestUi]::GetLastActivePopup($window)
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($confirmation, 6))
  Wait-Ui { [GSCodeNsisTestUi]::Contents($window).Contains('GSCode 제거 완료') }
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log'))) ('Inspect' + [Environment]::NewLine + 'ValidateRemoval' + [Environment]::NewLine)
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $target 'workspaces/plan/PLAN.md'))) 'preserve-plan'
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  if (-not $process.WaitForExit(5000)) { throw 'Fixture did not close after finish' }
  Assert-Equal $process.ExitCode 0
  Write-Host 'PASS 실제 화면: 이전 ZIP 설치의 제거 확인·완료와 사용자 파일 보존'
} finally { Stop-Fixture $process }
Write-Host '3 NSIS UI scenarios passed'
