param([Parameter(Mandatory)][string]$FixturePath, [switch]$FailureOnly)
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
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr window);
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
  public static void Close(IntPtr window) { PostMessage(window, 0x0112, new IntPtr(0xF060), IntPtr.Zero); }
  [StructLayout(LayoutKind.Sequential)] struct Rect { public int Left, Top, Right, Bottom; }
  [DllImport("user32.dll")] static extern bool GetClientRect(IntPtr window, out Rect rect);
  [DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr window);
  [DllImport("user32.dll")] static extern int ReleaseDC(IntPtr window, IntPtr dc);
  [DllImport("gdi32.dll")] static extern IntPtr SelectObject(IntPtr dc, IntPtr value);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int DrawText(IntPtr dc, string text, int count, ref Rect rect, uint format);
  public static bool TextFits(IntPtr control) {
    if (control == IntPtr.Zero) throw new Exception("Missing fixture text control");
    Rect bounds; GetClientRect(control, out bounds);
    var measured = bounds;
    var dc = GetDC(control);
    var oldFont = SelectObject(dc, SendMessage(control, 0x0031, IntPtr.Zero, IntPtr.Zero));
    try { DrawText(dc, Text(control), -1, ref measured, 0x10 | 0x400 | 0x800); return measured.Bottom <= bounds.Bottom; }
    finally { SelectObject(dc, oldFont); ReleaseDC(control, dc); }
  }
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
function Start-Fixture([switch]$Silent, [string]$FailClient = '', [switch]$Resume) {
  [IO.File]::WriteAllText((Join-Path $fixture 'actions.log'), '')
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = if ($Resume) { Join-Path $fixture 'resume/GSCode-Setup.exe' } elseif ($FailClient -eq 'registration') { Join-Path $fixture 'GSCode-Setup-Failure.exe' } else { $exe }
  $start.Arguments = $(if ($Silent) { '/S ' } else { '' }) + $(if ($Resume) { '/RESUME' } else { '/D=' + $target })
  $start.UseShellExecute = $false
  $start.EnvironmentVariables['GSCODE_NSIS_TEST_FAIL'] = $FailClient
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
if (-not $FailureOnly) {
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
$process = Start-Fixture -FailClient 'wsl-reboot'
try {
  $window = Wait-Page $process '구성 요소 선택'
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  $window = Wait-Page $process '재시작 후 설치를 계속합니다'
  $contents = [GSCodeNsisTestUi]::Contents($window)
  Assert-Equal ($contents.Contains('설치가 중단')) $false
  Assert-Equal ($contents.Contains('GSCode 설치 계속')) $true
  Assert-Equal ([GSCodeNsisTestUi]::GetLastActivePopup($window)) $window
  Assert-Equal ([GSCodeNsisTestUi]::Checked([GSCodeNsisTestUi]::Control($window, '나중에 직접 다시 시작합니다.'))) $true
  Assert-Equal ([GSCodeNsisTestUi]::Checked([GSCodeNsisTestUi]::Control($window, '작업을 저장했습니다. 지금 다시 시작합니다.'))) $false
  Assert-Equal ([GSCodeNsisTestUi]::TextFits([GSCodeNsisTestUi]::Control($window, '재시작 후 설치를 계속합니다'))) $true
  $resumeMessage = "Windows 재시작 뒤 나머지 설치를 진행합니다.`r`n`r`n같은 계정으로 로그인하면 설치기가 다시 열립니다. 열리지 않으면 바탕화면의 「GSCode 설치 계속」을 실행하세요."
  Assert-Equal ([GSCodeNsisTestUi]::TextFits([GSCodeNsisTestUi]::Control($window, $resumeMessage))) $true
  Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture 'resume/resume.json')) $true
  Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture '설치 계속.lnk')) $true
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log')) -match '(?m)^(Configure|Record)\r?$') $false
  # 실제 재부팅은 하지 않는다. 기본값인 나중 재시작으로 창을 정상 종료한다.
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  if (-not $process.WaitForExit(5000)) { throw 'Deferred restart did not close' }
  Assert-Equal $process.ExitCode 3010
  Write-Host 'PASS 실제 화면: 실패 표시 없는 재시작 대기·나중 기본값·정상 종료와 클릭 재개 바로가기'
} finally { Stop-Fixture $process }

$process = Start-Fixture -Resume
try {
  $window = Wait-Page $process '구성 요소 선택'
  Assert-Equal ([GSCodeNsisTestUi]::Contents($window).Contains('복구·업데이트 (권장)')) $false
  Assert-Equal ([IO.File]::ReadAllText((Join-Path $fixture 'actions.log')).Contains('ReadResume')) $true
  $runOncePath = 'HKCU:\Software\GSCodeInstallerTests\' + $fixtureId + '\RunOnce'
  Assert-Equal ((Get-ItemProperty -LiteralPath $runOncePath).PSObject.Properties.Name -contains 'GSCodeSetupResume') $false
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  $window = Wait-Page $process '포털을 새로고침하고 「설치 여부 확인」'
  $finishMessage = "앱과 GSCode 연결 설정을 준비했습니다.`r`n`r`n1. 선택한 ChatGPT(Codex)·Claude 앱을 완전히 종료한 뒤 다시 여세요.`r`n2. 앱 로그인과 GSCode 연결 동의를 마치세요.`r`n3. 포털을 새로고침하고 「설치 여부 확인」 후 기획을 시작하세요."
  Assert-Equal ([GSCodeNsisTestUi]::TextFits([GSCodeNsisTestUi]::Control($window, $finishMessage))) $true
  Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture '설치 계속.lnk')) $false
  Assert-Equal (Test-Path -LiteralPath (Join-Path $fixture 'resume/resume.json')) $false
  [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
  if (-not $process.WaitForExit(5000)) { throw 'Resumed setup did not finish' }
  Assert-Equal $process.ExitCode 0
  Write-Host 'PASS 실제 화면: 보관 EXE 재개·정상 설치 완료·다음 행동 안내·임시 바로가기 정리'
} finally { Stop-Fixture $process }
Write-Host '5 NSIS UI scenarios passed'
}

foreach ($case in @(
  @('inspect',1,'GSCode 설치 실패','기존 설치 확인'),
  @('wsl-failure',1,'GSCode 설치 실패','WSL2 준비'),
  @('wsl-cancel',1223,'GSCode 설치 취소','WSL2 준비'),
  @('docker-start-failure',1,'GSCode 설치 실패','Docker 엔진 시작'),
  @('claude',1,'GSCode 설치 실패','Claude 연결 설정'),
  @('rollback',1,'GSCode 설치 실패','Codex 연결 설정'),
  @('registration',1,'GSCode 설치 실패','Windows 실행 주소 등록')
)) {
  $target = Join-Path $fixture ('failure-' + $case[0])
  $plan = Join-Path $target 'workspaces/plan/PLAN.md'
  $null = New-Item -ItemType Directory -Force -Path (Split-Path -Parent $plan)
  [IO.File]::WriteAllText($plan, 'preserve-user-plan')
  $process = Start-Fixture -FailClient $case[0]
  try {
    if ($case[0] -ne 'inspect') {
      $window = Wait-Page $process '구성 요소 선택'
      [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 1))
    }
    $window = Wait-Page $process $case[2]
    $contents = [GSCodeNsisTestUi]::Contents($window)
    Assert-Equal ([GSCodeNsisTestUi]::GetLastActivePopup($window)) $window
    Assert-Equal ($contents.Contains($case[3])) $true
    Assert-Equal ($contents.Contains('종료 코드: ' + $case[1])) $true
    Assert-Equal ($contents.Contains('앱과 GSCode 연결 설정을 준비했습니다.')) $false
    Assert-Equal ([GSCodeNsisTestUi]::Control($window, '닫기')) ([GSCodeNsisTestUi]::GetDlgItem($window, 2))
    Assert-Equal ([GSCodeNsisTestUi]::IsWindowEnabled([GSCodeNsisTestUi]::GetDlgItem($window, 3))) $false
    Assert-Equal ([GSCodeNsisTestUi]::IsWindowVisible([GSCodeNsisTestUi]::GetDlgItem($window, 1))) $false
    $actions = [IO.File]::ReadAllLines((Join-Path $fixture 'actions.log'))
    if ($case[0] -in @('inspect','wsl-failure','wsl-cancel','docker-start-failure')) {
      Assert-Equal ($actions -contains 'Configure') $false
      Assert-Equal ($actions -contains 'BeginConnection') $false
    } else {
      Assert-Equal ($actions -contains 'RollbackConnection') $true
    }
    if ($case[0] -eq 'rollback') { Assert-Equal ($contents.Contains('GSCode-Recovery')) $true }
    Assert-Equal ([IO.File]::ReadAllText($plan)) 'preserve-user-plan'
    # 초기 검사 실패는 창의 X도 추가 확인창 없이 같은 오류 코드로 닫혀야 한다.
    if ($case[0] -eq 'inspect') { [GSCodeNsisTestUi]::Close($window) }
    else { [GSCodeNsisTestUi]::Click([GSCodeNsisTestUi]::GetDlgItem($window, 2)) }
    if (-not $process.WaitForExit(5000)) {
      Write-Host ([GSCodeNsisTestUi]::Contents($window))
      Write-Host ([GSCodeNsisTestUi]::Contents([GSCodeNsisTestUi]::GetLastActivePopup($window)))
      throw 'Failure summary did not close'
    }
    Assert-Equal $process.ExitCode $case[1]
    Write-Host ('PASS 실패 종료 화면·단계 안내·후속 작업 차단·복원·종료 코드: ' + $case[0])
  } finally { Stop-Fixture $process }
}
Write-Host '7 NSIS failure-page scenarios passed'
