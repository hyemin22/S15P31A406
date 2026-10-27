$ErrorActionPreference = 'Stop'
$modulePath = Join-Path $PSScriptRoot '../windows/GSCode.Prerequisites.psm1'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-prerequisites-test-' + [Guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($fixtureRoot)
$passed = 0
function Check([string]$Name, [scriptblock]$Action) { try { & $Action; $script:passed++; Write-Host ('PASS ' + $Name) } catch { throw ($Name + ': ' + $_.Exception.Message) } }
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }

foreach ($initial in @('', 'git', 'codex', 'git,codex')) {
  Check ('미설치 도구만 설치하고 이어가기: ' + $initial) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Initial, $Directory)
      $script:missingTools = @($Initial -split ',' | Where-Object { $_ })
      $script:installed = @()
      function script:Get-GSCodeMissingTools { return $script:missingTools }
      function script:Invoke-GSCodeGitInstall { $script:installed += 'git'; $script:missingTools = @($script:missingTools | Where-Object { $_ -ne 'git' }) }
      function script:Invoke-GSCodeCodexInstall { param($DownloadDirectory); $script:installed += 'codex'; $script:missingTools = @($script:missingTools | Where-Object { $_ -ne 'codex' }) }
      Install-GSCodePrerequisites $Directory
      return [pscustomobject]@{ installed = $script:installed; missing = $script:missingTools }
    } $initial $fixtureRoot
    Equal ($result.installed -join ',') $initial
    Equal $result.missing.Count 0
  }
}
Check '설치 취소·네트워크 오류 시 뒤 단계로 넘어가지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    param($Directory)
    $script:codexCalled = $false
    function script:Get-GSCodeMissingTools { return @('git', 'codex') }
    function script:Invoke-GSCodeGitInstall { throw 'cancelled' }
    function script:Invoke-GSCodeCodexInstall { $script:codexCalled = $true }
    $rejected = $false
    try { Install-GSCodePrerequisites $Directory } catch { $rejected = $true }
    return [pscustomobject]@{ rejected = $rejected; codexCalled = $script:codexCalled }
  } $fixtureRoot
  Equal $result.rejected $true
  Equal $result.codexCalled $false
}
Check '설치 명령이 성공해도 도구 재탐지 실패 시 중단' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    param($Directory)
    function script:Get-GSCodeMissingTools { return @('codex') }
    function script:Invoke-GSCodeCodexInstall { }
    $rejected = $false
    try { Install-GSCodePrerequisites $Directory } catch { $rejected = $true }
    return $rejected
  } $fixtureRoot
  Equal $result $true
}
foreach ($status in @('Valid', 'NotSigned', 'HashMismatch')) {
  Check ('Codex 다운로드의 게시자 서명 검사: ' + $status) {
    $module = Import-Module $modulePath -Force -PassThru
    $downloadRoot = Join-Path $fixtureRoot $status
    $result = & $module {
      param($Directory, $Status)
      $script:signatureStatus = $Status
      function script:Invoke-WebRequest { param([switch]$UseBasicParsing, [string]$Uri, [string]$OutFile, [int]$TimeoutSec); [IO.File]::WriteAllText($OutFile, '# fixture') }
      function script:Get-AuthenticodeSignature {
        param($LiteralPath)
        $certificate = [pscustomobject]@{}
        $certificate | Add-Member -MemberType ScriptMethod -Name GetNameInfo -Value { param($Type, $Issuer); return 'OpenAI OpCo, LLC' }
        return [pscustomobject]@{ Status = $script:signatureStatus; SignerCertificate = $certificate }
      }
      $rejected = $false
      try { $null = Get-GSCodeCodexInstaller $Directory } catch { $rejected = $true }
      return $rejected
    } $downloadRoot $status
    Equal $result ($status -ne 'Valid')
    if ($status -ne 'Valid') { Equal @(Get-ChildItem -LiteralPath $downloadRoot -File).Count 0 }
  }
}
Check '서명이 유효해도 다른 게시자 파일은 실행하지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $rejected = & $module {
    param($Directory)
    function script:Invoke-WebRequest { param([switch]$UseBasicParsing, $Uri, $OutFile, $TimeoutSec); [IO.File]::WriteAllText($OutFile, '# fixture') }
    function script:Get-AuthenticodeSignature {
      param($LiteralPath)
      $certificate = [pscustomobject]@{}
      $certificate | Add-Member -MemberType ScriptMethod -Name GetNameInfo -Value { param($Type, $Issuer); return 'Another Publisher' }
      return [pscustomobject]@{ Status = 'Valid'; SignerCertificate = $certificate }
    }
    try { $null = Get-GSCodeCodexInstaller $Directory; return $false } catch { return $true }
  } (Join-Path $fixtureRoot 'wrong-publisher')
  Equal $rejected $true
}
foreach ($exitCode in @(0, 23)) {
  Check ('공식 설치 실행 래퍼의 버전·대기·실패 처리: ' + $exitCode) {
    $module = Import-Module $modulePath -Force -PassThru
    $installer = Join-Path $fixtureRoot ('vendor-' + $exitCode + '.ps1')
    $marker = Join-Path $fixtureRoot ('version-' + $exitCode + '.txt')
    $body = 'param([string]$Release)' + [Environment]::NewLine + "[IO.File]::WriteAllText('" + $marker.Replace("'", "''") + "', " + '$Release' + ')' + [Environment]::NewLine + 'exit ' + $exitCode
    [IO.File]::WriteAllText($installer, $body)
    $result = & $module {
      param($Directory, $Installer)
      $script:installer = $Installer
      function script:Get-GSCodeCodexInstaller { param($DownloadDirectory); return $script:installer }
      $rejected = $false
      try { Invoke-GSCodeCodexInstall $Directory } catch { $rejected = $true }
      return $rejected
    } $fixtureRoot $installer
    Equal ([IO.File]::ReadAllText($marker)) '0.163.0'
    Equal $result ($exitCode -ne 0)
    Equal (Test-Path -LiteralPath $installer) $false
  }
}
foreach ($alreadyInstalled in @($true, $false)) {
  Check ('데스크톱 앱의 설치 여부 확인과 미설치만 준비: ' + $alreadyInstalled) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Directory, $Installed)
      $script:desktopInstalled = $Installed
      $script:desktopInstalls = 0
      function script:Get-GSCodeMissingTools { return @() }
      function script:Test-GSCodeDesktopInstalled { return $script:desktopInstalled }
      function script:Invoke-GSCodeDesktopInstall { $script:desktopInstalls++; $script:desktopInstalled = $true }
      Install-GSCodePrerequisites $Directory -IncludeDesktop
      return $script:desktopInstalls
    } $fixtureRoot $alreadyInstalled
    Equal $result ([int](-not $alreadyInstalled))
  }
}
foreach ($failure in @('cancelled', 'not-detected')) {
  Check ('데스크톱 앱 취소·재탐지 실패에서 중단: ' + $failure) {
    $module = Import-Module $modulePath -Force -PassThru
    $rejected = & $module {
      param($Directory, $Mode)
      $script:failureMode = $Mode
      function script:Get-GSCodeMissingTools { return @() }
      function script:Test-GSCodeDesktopInstalled { return $false }
      function script:Invoke-GSCodeDesktopInstall { if ($script:failureMode -eq 'cancelled') { throw 'cancelled' } }
      try { Install-GSCodePrerequisites $Directory -IncludeDesktop; return $false } catch { return $true }
    } $fixtureRoot $failure
    Equal $rejected $true
  }
}

Check 'Store 앱의 공식 설치 페이지를 열고 WinGet 약관 질문은 호출하지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    $script:storeUri = ''
    function script:Get-GSCodeWinget { throw 'Must not ask for terminal agreements' }
    function script:Start-Process { param($FilePath, $ErrorAction); $script:storeUri = $FilePath }
    function script:Wait-GSCodeDesktopInstall { return $true }
    Invoke-GSCodeDesktopInstall
    return $script:storeUri
  }
  Equal $result 'ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS'
}
Check 'Store 열기 실패는 대기창이나 다음 설치로 넘어가지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    $script:waitCalled = $false
    function script:Start-Process { param($FilePath, $ErrorAction); throw 'No Store handler' }
    function script:Wait-GSCodeDesktopInstall { $script:waitCalled = $true; return $true }
    $rejected = $false
    try { Invoke-GSCodeDesktopInstall } catch { $rejected = $true }
    return [pscustomobject]@{ rejected = $rejected; waited = $script:waitCalled }
  }
  Equal $result.rejected $true
  Equal $result.waited $false
}
Check 'Store 설치 대기창을 닫으면 설치 완료로 처리하지 않음' {
  $module = Import-Module $modulePath -Force -PassThru
  $rejected = & $module {
    function script:Open-GSCodeDesktopStore { }
    function script:Wait-GSCodeDesktopInstall { return $false }
    try { Invoke-GSCodeDesktopInstall; return $false } catch { return $true }
  }
  Equal $rejected $true
}
Check '실제 한국어 설치 대기창 구성·취소 처리와 화면 렌더링 (창은 열지 않음)' {
  $module = Import-Module $modulePath -Force -PassThru
  $result = & $module {
    param($Directory)
    $script:previewFile = Join-Path $Directory 'store-install-dialog.png'
    function script:Show-GSCodeDesktopInstallDialog {
      param($Dialog)
      if ($Dialog.Text -ne 'GSCode 시작 준비' -or $Dialog.Controls.Count -ne 5) { throw 'Install dialog layout missing' }
      if ($Dialog.CancelButton.Text -ne '설치 그만두기') { throw 'Cancel button missing' }
      $Dialog.Opacity = 0
      $Dialog.ShowInTaskbar = $false
      $Dialog.Show()
      $Dialog.Update()
      $bitmap = New-Object Drawing.Bitmap($Dialog.Width, $Dialog.Height)
      try {
        $Dialog.DrawToBitmap($bitmap, [Drawing.Rectangle]::new(0, 0, $Dialog.Width, $Dialog.Height))
        $bitmap.Save($script:previewFile, [Drawing.Imaging.ImageFormat]::Png)
      } finally { $bitmap.Dispose(); $Dialog.Hide() }
      # 닫기/취소는 waiting 상태로 끝나며 완료로 간주하지 않는다.
    }
    $installed = Wait-GSCodeDesktopInstall
    return [pscustomobject]@{ installed = $installed; previewFile = $script:previewFile }
  } $fixtureRoot
  Equal $result.installed $false
  Equal (Test-Path -LiteralPath $result.previewFile -PathType Leaf) $true
}
Check '대기창에서 설치 감지 완료를 받으면 다음 단계로 진행' {
  $module = Import-Module $modulePath -Force -PassThru
  $installed = & $module {
    function script:Show-GSCodeDesktopInstallDialog { param($Dialog); $Dialog.Tag = 'installed' }
    return Wait-GSCodeDesktopInstall
  }
  Equal $installed $true
}


Check '실제 대기창 타이머가 설치 완료를 감지해 자동으로 닫힘 (투명한 테스트 창)' {
  $module = Import-Module $modulePath -Force -PassThru
  $installed = & $module {
    function script:Test-GSCodeDesktopInstalled { return $true }
    function script:Show-GSCodeDesktopInstallDialog {
      param($Dialog)
      $Dialog.Opacity = 0
      $Dialog.ShowInTaskbar = $false
      $null = $Dialog.ShowDialog()
    }
    return Wait-GSCodeDesktopInstall
  }
  Equal $installed $true
}

Write-Host "$passed prerequisite scenarios passed; fixtures: $fixtureRoot"
