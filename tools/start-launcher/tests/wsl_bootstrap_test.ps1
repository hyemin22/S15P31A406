$ErrorActionPreference = 'Stop'
$fixture = Join-Path $env:TEMP ('gscode-wsl-console-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixture
$exe = Join-Path $fixture 'wsl-fixture.exe'
Add-Type -OutputAssembly $exe -OutputType ConsoleApplication -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
public static class WslBootstrapFixture {
  [DllImport("kernel32.dll")] static extern IntPtr GetConsoleWindow();
  [DllImport("kernel32.dll")] static extern IntPtr GetStdHandle(int n);
  [DllImport("kernel32.dll")] static extern uint GetFileType(IntPtr h);
  public static int Main(string[] args) {
    if (args[0] == "--version") { Console.WriteLine("WSL version: 2.6.1.0"); return 0; }
    bool console = GetConsoleWindow() != IntPtr.Zero && GetFileType(GetStdHandle(-11)) == 2;
    File.WriteAllText(Environment.GetEnvironmentVariable("GSCODE_WSL_BOOTSTRAP_LOG"), console ? "console" : "redirected");
    if (!console) return 87;
    return args[0] == "--install" ? 3010 : 0;
  }
}
'@
$module = Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Wsl.psm1') -Force -PassThru
& $module { param($Path); $script:fixtureExe=$Path; function script:Get-GSCodeWslPath { return $script:fixtureExe } } $exe
function Equal($Actual,$Expected) { if($Actual -cne $Expected){throw ('Expected ['+$Expected+'], got ['+$Actual+']')} }
$previous = $env:GSCODE_WSL_BOOTSTRAP_LOG
try {
  $env:GSCODE_WSL_BOOTSTRAP_LOG = Join-Path $fixture 'console-mode.txt'
  $version = & $module { Invoke-GSCodeWslCommand '--version' }
  Equal $version.code 0
  Equal $version.output.Contains('2.6.1.0') $true
  Write-Host 'PASS WSL 버전 조회는 숨긴 프로세스의 출력 캡처 유지'
  $install = & $module { Invoke-GSCodeWslCommand '--install --no-distribution --web-download' }
  Equal $install.code 3010
  Equal ([IO.File]::ReadAllText($env:GSCODE_WSL_BOOTSTRAP_LOG)) 'console'
  Write-Host 'PASS WSL 최초 설치는 실제 콘솔을 제공하고 재부팅 필요 종료 코드 유지'
  $update = & $module { Invoke-GSCodeWslCommand '--update --web-download' }
  Equal $update.code 0
  Equal ([IO.File]::ReadAllText($env:GSCODE_WSL_BOOTSTRAP_LOG)) 'console'
  Write-Host 'PASS WSL 업데이트도 콘솔에서 실행하고 성공 종료 코드 유지'
} finally { $env:GSCODE_WSL_BOOTSTRAP_LOG=$previous }
