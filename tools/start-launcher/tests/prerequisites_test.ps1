$ErrorActionPreference = 'Stop'
$modulePath = Join-Path $PSScriptRoot '../windows/GSCode.Prerequisites.psm1'
$passed = 0
function Check([string]$Name, [scriptblock]$Action) { try { & $Action; $script:passed++; Write-Host ('PASS ' + $Name) } catch { throw ($Name + ': ' + $_.Exception.Message) } }
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }

Check 'ChatGPT는 msstore 범위 강제 없이 약관 자동 동의·무인 설치하고 종료를 기다림' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    $script:request = $null
    function script:Get-GSCodeWinget { return @{ Source = 'fixture-winget.exe' } }
    function script:Start-Process {
      param($FilePath, $ArgumentList, $WindowStyle, [switch]$Wait, [switch]$PassThru)
      $script:request = @{ file = $FilePath; arguments = $ArgumentList; window = $WindowStyle; wait = $Wait.IsPresent; passThru = $PassThru.IsPresent }
      return ([pscustomobject]@{ ExitCode = 0 } | Add-Member -MemberType ScriptMethod -Name Dispose -Value { } -PassThru)
    }
    Invoke-GSCodeDesktopInstall
    return $script:request
  }
  Equal $result.file 'fixture-winget.exe'
  Equal $result.arguments 'install --id 9PLM9XGG6VKS --exact --source msstore --silent --accept-source-agreements --accept-package-agreements --no-upgrade'
  Equal ($result.arguments -match '--scope') $false
  Equal $result.window 'Hidden'
  Equal $result.wait $true
  Equal $result.passThru $true
}

foreach ($mode in @('winget-missing', 'start-failed', 'cancelled', 'failed', 'reboot')) {
  Check ('ChatGPT 설치 실패·취소·재부팅에서 다음 단계 중단: ' + $mode) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Mode)
      $script:mode = $Mode; $script:continued = $false
      function script:Get-GSCodeWinget {
        if ($script:mode -eq 'winget-missing') { throw 'fixture-winget-missing' }
        return @{ Source = 'fixture-winget.exe' }
      }
      function script:Start-Process {
        param($FilePath, $ArgumentList, $WindowStyle, [switch]$Wait, [switch]$PassThru)
        if ($script:mode -eq 'start-failed') { throw 'fixture-start-failed' }
        $code = switch ($script:mode) { 'cancelled' { 1223 }; 'reboot' { 3010 }; default { 1 } }
        return ([pscustomobject]@{ ExitCode = $code } | Add-Member -MemberType ScriptMethod -Name Dispose -Value { } -PassThru)
      }
      $message = ''
      try { Invoke-GSCodeDesktopInstall; $script:continued = $true } catch { $message = $_.Exception.Message }
      return @{ continued = $script:continued; message = $message }
    } $mode
    Equal $result.continued $false
    Equal ([string]::IsNullOrWhiteSpace($result.message)) $false
    if ($mode -eq 'reboot') { Equal $result.message.Contains('재시작') $true }
  }
}

Check 'winget 성공이어도 ChatGPT 앱을 재탐지하지 못하면 설치 완료로 처리하지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $rejected = & $module {
    function script:Get-GSCodeMissingTools { return @() }
    function script:Test-GSCodeDesktopInstalled { return $false }
    function script:Invoke-GSCodeDesktopInstall { }
    try { Install-GSCodePrerequisites ''; return $false } catch { return $true }
  }
  Equal $rejected $true
}

Write-Host "$passed prerequisite scenarios passed"
