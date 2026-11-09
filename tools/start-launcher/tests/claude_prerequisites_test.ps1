$ErrorActionPreference = 'Stop'
$path = Join-Path $PSScriptRoot '../windows/GSCode.Prerequisites.psm1'
$passed = 0
function Equal($Actual, $Expected) { if ($Actual -ne $Expected) { throw "Expected <$Expected>, got <$Actual>" } }
function Check([string]$Name, [scriptblock]$Body) { & $Body; $script:passed++; Write-Host ('PASS ' + $Name) }
foreach ($initial in @('', 'git')) {
  foreach ($desktopInstalled in @($true, $false)) {
    Check ('Claude 앱·Git 미설치만 준비: ' + $initial + '/' + $desktopInstalled) {
      $module = Import-Module $path -Force -PassThru
      $result = & $module {
        param($Initial, $DesktopInstalled)
        $script:missing = @($Initial -split ',' | Where-Object { $_ }); $script:installed = @(); $script:desktop = $DesktopInstalled; $script:desktopInstalls = 0
        function script:Get-GSCodeMissingTools { param($Client); if ($Client -ne 'claude') { throw 'Wrong client' }; return $script:missing }
        function script:Invoke-GSCodeGitInstall { $script:installed += 'git'; $script:missing = @($script:missing | Where-Object { $_ -ne 'git' }) }
        function script:Test-GSCodeClaudeDesktopInstalled { return $script:desktop }
        function script:Invoke-GSCodeClaudeDesktopInstall { $script:desktop = $true; $script:desktopInstalls++ }
        function script:Initialize-GSCodeDocker { throw 'Docker was not selected' }
        Install-GSCodePrerequisites 'unused' -Client claude -IncludeDesktop
        return [pscustomobject]@{ installed = $script:installed; desktop = $script:desktop; desktopInstalls = $script:desktopInstalls }
      } $initial $desktopInstalled
      Equal ($result.installed -join ',') $initial; Equal $result.desktop $true
      Equal $result.desktopInstalls ([int](-not $desktopInstalled))
    }
  }
}
foreach ($scenario in @('ready', 'start', 'install', 'cancel', 'missing-after-install', 'timeout')) {
  Check ('Docker 준비 상태와 취소 처리: ' + $scenario) {
    $module = Import-Module $path -Force -PassThru
    $result = & $module {
      param($Scenario)
      $script:scenario = $Scenario; $script:installed = $Scenario -in @('ready', 'start', 'timeout'); $script:running = $Scenario -eq 'ready'; $script:calls = @()
      function script:Get-GSCodeDockerState { return [pscustomobject]@{ installed = $script:installed; running = $script:running } }
      function script:Invoke-GSCodeDockerInstall { $script:calls += 'install'; if ($script:scenario -eq 'cancel') { throw 'cancelled' }; $script:installed = $script:scenario -ne 'missing-after-install' }
      function script:Start-GSCodeDockerDesktop { $script:calls += 'start'; $script:running = $script:scenario -ne 'timeout' }
      function script:New-GSCodePrerequisiteTimer { return [pscustomobject]@{ Elapsed = [pscustomobject]@{ TotalSeconds = 301 } } }
      function script:Start-Sleep { param($Seconds) }
      $failed = $false; try { Initialize-GSCodeDocker } catch { $failed = $true }
      return [pscustomobject]@{ failed = $failed; calls = ($script:calls -join ',') }
    } $scenario
    Equal $result.failed ($scenario -in @('cancel', 'missing-after-install', 'timeout'))
    $calls = switch ($scenario) { 'ready' { '' }; 'start' { 'start' }; 'timeout' { 'start' }; 'install' { 'install,start' }; default { 'install' } }
    Equal $result.calls $calls
  }
}
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
foreach ($client in @('claude', 'codex')) {
  foreach ($docker in @($false, $true)) {
    Check ('선택 창 없이 묶음의 도구·Docker 선택을 사용: ' + $client + '/' + $docker) {
      $settings = Get-GSCodeInstallSettings ([pscustomobject]@{ client = $client; includeDocker = $docker }) $client
      Equal $settings.client $client; Equal $settings.includeDocker $docker
    }
  }
}
foreach ($config in @([pscustomobject]@{client='other'}, [pscustomobject]@{client='claude';includeDocker='false'})) {
  Check '잘못된 설치 묶음의 도구·Docker 값은 거절' {
    $rejected=$false; try { $null=Get-GSCodeInstallSettings $config } catch { $rejected=$true }; Equal $rejected $true
  }
}
Check '다른 도구의 실행 파일은 잘못 설치하지 않음' {
  $rejected=$false; try { $null=Get-GSCodeInstallSettings ([pscustomobject]@{client='claude'}) 'codex' } catch { $rejected=$true }; Equal $rejected $true
}
Check '설치 스크립트에 AI 선택 창 호출이 없음' {
  $source=[IO.File]::ReadAllText((Join-Path $PSScriptRoot '../windows/Install-GSCode.ps1'))
  Equal ($source -match 'InstallUi|ShowDialog|Show-GSCodeInstallOptions') $false
  Equal (Test-Path -LiteralPath (Join-Path $PSScriptRoot '../windows/GSCode.InstallUi.psm1')) $false
}
Write-Host ($passed.ToString() + ' Claude/Docker prerequisite scenarios passed')
