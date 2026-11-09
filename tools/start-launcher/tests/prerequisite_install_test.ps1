param([Parameter(Mandatory)][string]$MakensisPath)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-install-test-' + [Guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($fixture)
$winget = Join-Path $fixture 'winget.exe'
$utf8 = [Text.UTF8Encoding]::new($true)
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
# 공식 패키지의 설치 범위를 재현하며 외부 설치·통신은 하지 않는다.
Add-Type -OutputAssembly $winget -OutputType ConsoleApplication -TypeDefinition @'
using System;
using System.IO;
public class WingetFixture {
  public static int Main(string[] args) {
    File.WriteAllLines(Environment.GetEnvironmentVariable("GSCODE_INSTALL_TEST_LOG"), args);
    string id = "", scope = "";
    for (int i = 0; i < args.Length - 1; i++) {
      if (args[i] == "--id") id = args[i + 1];
      if (args[i] == "--scope") scope = args[i + 1];
    }
    if ((id == "Docker.DockerDesktop" && scope != "machine") ||
        (id == "Git.Git" && scope != "user" && scope != "machine")) return unchecked((int)0x8A150010);
    return Int32.Parse(Environment.GetEnvironmentVariable("GSCODE_INSTALL_TEST_CODE"));
  }
}
'@
$previousLog = $env:GSCODE_INSTALL_TEST_LOG
$previousCode = $env:GSCODE_INSTALL_TEST_CODE
$env:GSCODE_INSTALL_TEST_LOG = Join-Path $fixture 'arguments.txt'
try {
  $env:GSCODE_INSTALL_TEST_CODE = '0'
  & $winget install --id Docker.DockerDesktop --scope user
  Equal $LASTEXITCODE -1978335216
  Write-Host 'PASS Docker 사용자 범위 강제 시 실제 오류 코드 재현'
  foreach ($tool in @('Docker', 'Git')) {
    foreach ($code in @(0, 3010, -1978335216, 1223, 1)) {
      $env:GSCODE_INSTALL_TEST_CODE = [string]$code
      $module = Import-Module (Join-Path $root 'windows/GSCode.Prerequisites.psm1') -Force -PassThru
      $message = & $module {
        param($Path, $Tool)
        $script:fakeWingetPath = $Path
        function script:Get-GSCodeWinget { return [pscustomobject]@{ Source = $script:fakeWingetPath } }
        try {
          if ($Tool -eq 'Docker') { Invoke-GSCodeDockerInstall } else { Invoke-GSCodeGitInstall }
          return ''
        } catch { return $_.Exception.Message }
      } $winget $tool
      Equal ([string]::IsNullOrEmpty($message)) ($code -eq 0 -or ($tool -eq 'Git' -and $code -eq 3010))
      if ($tool -eq 'Docker' -and $code -eq -1978335216) { Equal $message.Contains('0x8A150010') $true }
      $arguments = [IO.File]::ReadAllLines($env:GSCODE_INSTALL_TEST_LOG)
      Equal $arguments[([Array]::IndexOf($arguments, '--scope') + 1)] $(if ($tool -eq 'Docker') { 'machine' } else { 'user' })
      if ($tool -eq 'Docker') { Equal $arguments[([Array]::IndexOf($arguments, '--override') + 1)] 'install --quiet --backend=wsl-2 --no-windows-containers' }
      Equal ($arguments -contains '--silent') $true
      Equal ($arguments -contains '--interactive') $false
    }
    Write-Host ('PASS PowerShell 실제 설치 명령·실패 처리: ' + $tool)
  }
  # 배포 원본의 매크로와 호출문을 그대로 컴파일한다. OS 설치는 위 EXE로만 대체한다.
  $source = [IO.File]::ReadAllText((Join-Path $root 'installer/GSCode-Setup.nsi'))
  $macro = [regex]::Match($source, '(?ms)^!macro InstallWinget .*?^!macroend').Value
  if (-not $macro) { throw 'InstallWinget macro missing' }
  $reportMacro = [regex]::Match($source, '(?ms)^!macro ReportFailure .*?^!macroend').Value
  if (-not $reportMacro) { throw 'ReportFailure macro missing' }
  $macro = $reportMacro + [Environment]::NewLine + $macro
  foreach ($id in @('Docker.DockerDesktop', 'Git.Git', 'Anthropic.Claude')) {
    $call = [regex]::Match($source, '(?m)^\s*!insertmacro InstallWinget "' + [regex]::Escape($id) + '"[^\r\n]*').Value.Trim()
    if (-not $call) { throw ('Installer call missing: ' + $id) }
    $exe = Join-Path $fixture ($id + '.exe')
    $script = Join-Path $fixture ($id + '.nsi')
    $template = @'
Unicode true
RequestExecutionLevel user
SilentInstall silent
!include "LogicLib.nsh"
OutFile "@EXE@"
Var WingetPath
Var ExitCode
Var Output
Var RuntimeRebootRequired
Var FailureMessage
; 이 검사는 패키지 범위와 명령만 검사한다. 재개 등록은 nsis_test의 격리 레지스트리에서 검사한다.
!macro ClearPendingResume
!macroend
Function RegisterResume
  StrCpy $ExitCode "0"
FunctionEnd
Function RequestRestart
  SetErrorLevel 3010
  Abort
FunctionEnd
Function RequireWinget
  StrCpy $WingetPath "@WINGET@"
FunctionEnd
@MACRO@
Section
  @CALL@
  ${If} $RuntimeRebootRequired == "1"
    Call RequestRestart
  ${EndIf}
  SetErrorLevel 0
SectionEnd
'@
    [IO.File]::WriteAllText($script, $template.Replace('@EXE@', $exe).Replace('@WINGET@', $winget).Replace('@MACRO@', $macro).Replace('@CALL@', $call), $utf8)
    & $MakensisPath /V2 $script
    Equal $LASTEXITCODE 0
    foreach ($code in @(0, 3010, -1978335216, 1223, 1)) {
      $env:GSCODE_INSTALL_TEST_CODE = [string]$code
      $start = New-Object Diagnostics.ProcessStartInfo
      $start.FileName = $exe; $start.UseShellExecute = $false; $start.CreateNoWindow = $true
      $process = [Diagnostics.Process]::Start($start)
      try {
        if (-not $process.WaitForExit(15000)) { $process.Kill(); throw 'Fixture timed out' }
        Equal $process.ExitCode $(if ($code -in @(0,3010)) { $code } else { 1 })
      } finally { $process.Dispose() }
      $arguments = [IO.File]::ReadAllLines($env:GSCODE_INSTALL_TEST_LOG)
      Equal $arguments[([Array]::IndexOf($arguments, '--id') + 1)] $id
      Equal $arguments[([Array]::IndexOf($arguments, '--scope') + 1)] $(if ($id -eq 'Docker.DockerDesktop') { 'machine' } else { 'user' })
      if ($id -eq 'Docker.DockerDesktop') { Equal $arguments[([Array]::IndexOf($arguments, '--override') + 1)] 'install --quiet --backend=wsl-2 --no-windows-containers' }
      Equal ($arguments -contains '--silent') ($id -in @('Git.Git','Docker.DockerDesktop'))
      Equal ($arguments -contains '--interactive') ($id -eq 'Anthropic.Claude')
    }
    Write-Host ('PASS 실제 NSIS 명령·성공·재부팅·범위 불일치·취소·실패: ' + $id)
  }
} finally {
  $env:GSCODE_INSTALL_TEST_LOG = $previousLog
  $env:GSCODE_INSTALL_TEST_CODE = $previousCode
}
Write-Host ('설치 회귀 검사 완료; fixture: ' + $fixture)
