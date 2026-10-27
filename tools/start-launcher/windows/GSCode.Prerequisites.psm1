Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Update-GSCodeToolPath {
  # 설치 직후에도 기존 브라우저가 가진 오래된 PATH 대신 새 사용자 PATH를 함께 읽는다.
  $parts = @($env:Path -split ';')
  foreach ($scope in @('Machine', 'User')) {
    $configured = [Environment]::GetEnvironmentVariable('Path', $scope)
    foreach ($part in @($configured -split ';')) {
      $expanded = [Environment]::ExpandEnvironmentVariables($part)
      if ($expanded -and $parts -notcontains $expanded) { $parts += $expanded }
    }
  }
  $knownBins = @(
    (Join-Path $env:USERPROFILE '.local/bin'),
    (Join-Path $env:LOCALAPPDATA 'Programs/OpenAI/Codex/bin'),
    (Join-Path $env:LOCALAPPDATA 'Programs/Git/cmd'),
    (Join-Path $env:ProgramFiles 'Git/cmd'),
    (Join-Path $env:LOCALAPPDATA 'Microsoft/WindowsApps'),
    (Join-Path $env:LOCALAPPDATA 'Programs/DockerDesktop/resources/bin'),
    (Join-Path $env:ProgramFiles 'Docker/Docker/resources/bin')
  )
  foreach ($part in $knownBins) {
    if ((Test-Path -LiteralPath $part -PathType Container) -and $parts -notcontains $part) { $parts += $part }
  }
  $env:Path = $parts -join ';'
}

function Get-GSCodeMissingTools([ValidateSet('codex', 'claude')][string]$Client = 'codex') {
  Update-GSCodeToolPath
  $missing = @()
  foreach ($tool in @('git', $(if ($Client -eq 'claude') { 'claude' } else { 'codex' }))) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { $missing += $tool }
  }
  return $missing
}

function Get-GSCodeWinget {
  $winget = Get-Command winget -ErrorAction SilentlyContinue
  if (-not $winget) {
    Start-Process 'https://aka.ms/getwinget'
    $null = Read-Host '열린 화면에서 앱 설치 관리자를 설치한 뒤 Enter를 눌러 주세요'
    Update-GSCodeToolPath
    $winget = Get-Command winget -ErrorAction SilentlyContinue
    if (-not $winget) { throw '앱 설치 관리자를 확인하지 못했어요. 설치를 마친 뒤 시작 도우미를 다시 실행해 주세요.' }
  }
  return $winget
}

function Invoke-GSCodeGitInstall {
  $winget = Get-GSCodeWinget
  Write-Host 'Git을 다운로드하고 설치하고 있어요. 설치·동의 화면이 나오면 진행해 주세요.'
  & $winget.Source install --id Git.Git --exact --source winget --scope user --interactive --no-upgrade
  if ($LASTEXITCODE -ne 0 -and $LASTEXITCODE -ne 3010) { throw 'Git 설치를 완료하지 못했어요. 취소했거나 회사 PC에서 설치를 제한했는지 확인한 뒤 다시 실행해 주세요.' }
}

function Test-GSCodeDesktopInstalled {
  $packages = @(Get-AppxPackage -Name OpenAI.Codex -ErrorAction Stop)
  return $packages.Count -gt 0
}

function Open-GSCodeDesktopStore {
  try {
    Start-Process -FilePath 'ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS' -ErrorAction Stop
  } catch {
    throw 'Microsoft Store를 열지 못했어요. PC의 Store 사용 정책을 확인한 뒤 시작 도우미를 다시 실행해 주세요.'
  }
}

function Show-GSCodeDesktopInstallDialog($Dialog) {
  $null = $Dialog.ShowDialog()
}

function Wait-GSCodeDesktopInstall {
  Add-Type -AssemblyName System.Windows.Forms
  Add-Type -AssemblyName System.Drawing
  [Windows.Forms.Application]::EnableVisualStyles()
  $form = New-Object Windows.Forms.Form
  $timer = New-Object Windows.Forms.Timer
  try {
    $form.Text = 'GSCode 시작 준비'
    $form.ClientSize = New-Object Drawing.Size(540, 240)
    $form.AutoScaleMode = [Windows.Forms.AutoScaleMode]::Dpi
    $form.FormBorderStyle = [Windows.Forms.FormBorderStyle]::FixedDialog
    $form.StartPosition = [Windows.Forms.FormStartPosition]::CenterScreen
    $form.MaximizeBox = $false
    $form.Font = New-Object Drawing.Font('맑은 고딕', 10)
    $form.Tag = 'waiting'
    $title = New-Object Windows.Forms.Label
    $title.Text = '열린 Microsoft Store에서 앱을 설치해 주세요'
    $title.Location = New-Object Drawing.Point(24, 22)
    $title.Size = New-Object Drawing.Size(492, 30)
    $description = New-Object Windows.Forms.Label
    $description.Text = '스토어에서 설치·동의를 진행하면 자동으로 다음 단계로 넘어가요.' + [Environment]::NewLine + '스토어에는 앱 이름이 ChatGPT로 표시될 수 있어요.'
    $description.Location = New-Object Drawing.Point(24, 62)
    $description.Size = New-Object Drawing.Size(492, 56)
    $progress = New-Object Windows.Forms.ProgressBar
    $progress.Location = New-Object Drawing.Point(24, 132)
    $progress.Size = New-Object Drawing.Size(492, 14)
    $progress.Style = [Windows.Forms.ProgressBarStyle]::Marquee
    $reopen = New-Object Windows.Forms.Button
    $reopen.Text = '스토어 다시 열기'
    $reopen.Location = New-Object Drawing.Point(24, 174)
    $reopen.Size = New-Object Drawing.Size(165, 38)
    $reopen.Add_Click({
      try { Open-GSCodeDesktopStore } catch {
        $null = [Windows.Forms.MessageBox]::Show($form, $_.Exception.Message, '스토어 연결 확인', [Windows.Forms.MessageBoxButtons]::OK, [Windows.Forms.MessageBoxIcon]::Warning)
      }
    })
    $cancel = New-Object Windows.Forms.Button
    $cancel.Text = '설치 그만두기'
    $cancel.Location = New-Object Drawing.Point(351, 174)
    $cancel.Size = New-Object Drawing.Size(165, 38)
    $cancel.DialogResult = [Windows.Forms.DialogResult]::Cancel
    $form.CancelButton = $cancel
    $form.Controls.AddRange(@($title, $description, $progress, $reopen, $cancel))
    $timer.Interval = 3000
    $timer.Add_Tick({
      try {
        if (Test-GSCodeDesktopInstalled) {
          $form.Tag = 'installed'
          $form.DialogResult = [Windows.Forms.DialogResult]::OK
          $form.Close()
        }
      } catch {
        $form.Tag = 'failed'
        $form.DialogResult = [Windows.Forms.DialogResult]::Abort
        $form.Close()
      }
    })
    $form.Add_Shown({ $timer.Start() })
    Show-GSCodeDesktopInstallDialog $form
    if ($form.Tag -eq 'failed') { throw '앱 설치 상태를 확인하지 못했어요. PC 설치 정책을 확인한 뒤 다시 실행해 주세요.' }
    return $form.Tag -eq 'installed'
  } finally {
    $timer.Stop()
    $timer.Dispose()
    $form.Dispose()
  }
}

function Invoke-GSCodeDesktopInstall {
  Write-Host 'Microsoft Store에서 앱을 설치해 주세요. 설치가 끝나면 자동으로 이어갑니다.'
  Open-GSCodeDesktopStore
  if (-not (Wait-GSCodeDesktopInstall)) { throw '앱 설치를 중단했어요. 다시 준비하려면 시작 도우미를 실행해 주세요.' }
}

function Get-GSCodeCodexInstaller([string]$DownloadDirectory) {
  $null = [IO.Directory]::CreateDirectory($DownloadDirectory)
  $installer = Join-Path $DownloadDirectory ('codex-install-' + [Guid]::NewGuid().ToString('N') + '.ps1')
  try {
    Invoke-WebRequest -UseBasicParsing -Uri 'https://chatgpt.com/codex/install.ps1' -OutFile $installer -TimeoutSec 90
    $signature = Get-AuthenticodeSignature -LiteralPath $installer
    $publisher = if ($signature.SignerCertificate) { $signature.SignerCertificate.GetNameInfo([Security.Cryptography.X509Certificates.X509NameType]::SimpleName, $false) } else { '' }
    if ($signature.Status -ne 'Valid' -or $publisher -notin @('OpenAI OpCo, LLC', 'OpenAI, Inc.')) {
      throw 'Codex 설치 파일의 게시자를 확인하지 못해 실행하지 않았어요. 잠시 후 다시 시도해 주세요.'
    }
    return $installer
  } catch {
    if (Test-Path -LiteralPath $installer -PathType Leaf) { Remove-Item -LiteralPath $installer -Force }
    throw
  }
}

function Invoke-GSCodeCodexInstall([string]$DownloadDirectory) {
  Write-Host 'Codex를 다운로드하고 설치하고 있어요.'
  $installer = Get-GSCodeCodexInstaller $DownloadDirectory
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Join-Path $PSHOME 'powershell.exe'
  $start.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File "' + $installer + '" -Release 0.163.0'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.EnvironmentVariables['CODEX_NON_INTERACTIVE'] = '1'
  $process = $null
  try {
    $process = [Diagnostics.Process]::Start($start)
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Codex 설치를 완료하지 못했어요. 인터넷 연결과 PC 설치 정책을 확인한 뒤 다시 실행해 주세요.' }
  } finally {
    if ($null -ne $process) { $process.Dispose() }
    if (Test-Path -LiteralPath $installer -PathType Leaf) { Remove-Item -LiteralPath $installer -Force }
  }
}

function Install-GSCodePrerequisites([string]$DownloadDirectory, [switch]$IncludeDesktop, [ValidateSet('codex', 'claude')][string]$Client = 'codex', [switch]$IncludeDocker) {
  if ($Client -eq 'claude') {
    Install-GSCodeClaudePrerequisites $DownloadDirectory -IncludeDesktop:$IncludeDesktop
    if ($IncludeDocker) { Initialize-GSCodeDocker }
    return
  }
  $missing = @(Get-GSCodeMissingTools)
  $desktopMissing = $IncludeDesktop -and -not (Test-GSCodeDesktopInstalled)
  if ($missing.Count -eq 0 -and -not $desktopMissing) {
    Write-Host 'Codex와 Git이 준비되어 있어요. 기존 설치를 그대로 사용할게요.'
    if ($IncludeDocker) { Initialize-GSCodeDocker }
    return
  }
  if ($missing -contains 'git') {
    Invoke-GSCodeGitInstall
    if (@(Get-GSCodeMissingTools) -contains 'git') { throw 'Git 설치 후 실행 파일을 확인하지 못했어요. PC를 다시 로그인한 뒤 시작 도우미를 실행해 주세요.' }
  }
  if (@(Get-GSCodeMissingTools) -contains 'codex') {
    Invoke-GSCodeCodexInstall $DownloadDirectory
    if (@(Get-GSCodeMissingTools) -contains 'codex') { throw 'Codex 설치 후 실행 파일을 확인하지 못했어요. 시작 도우미를 다시 실행해 주세요.' }
  }
  if ($desktopMissing) {
    Invoke-GSCodeDesktopInstall
    if (-not (Test-GSCodeDesktopInstalled)) { throw 'Codex 앱 설치 후 실행 파일을 확인하지 못했어요. 시작 도우미를 다시 실행해 주세요.' }
  }
  Write-Host '필요한 프로그램 준비를 마쳤어요. GSCode 설치를 이어갈게요.' -ForegroundColor Green
  if ($IncludeDocker) { Initialize-GSCodeDocker }
}

function Invoke-GSCodeClaudeInstall {
  $winget = Get-GSCodeWinget
  Write-Host 'Claude Code를 설치하고 있어요. 설치·동의 화면이 나오면 진행해 주세요.'
  & $winget.Source install --id Anthropic.ClaudeCode --exact --source winget --scope user --interactive --no-upgrade
  if ($LASTEXITCODE -ne 0) { throw 'Claude Code 설치를 마치지 못했어요. 취소·재시작 여부를 확인한 뒤 다시 실행해 주세요.' }
}

function Test-GSCodeClaudeDesktopInstalled {
  $packages = @(Get-AppxPackage -ErrorAction Stop | Where-Object { $_.Name -match '^Claude$|^Anthropic\.Claude' })
  if ($packages.Count) { return $true }
  foreach ($path in @('Registry::HKEY_CLASSES_ROOT\claude\shell\open', 'HKCU:\Software\Classes\claude\shell\open')) {
    if (Test-Path -LiteralPath $path) { return $true }
  }
  return $false
}

function Invoke-GSCodeClaudeDesktopInstall {
  $winget = Get-GSCodeWinget
  Write-Host 'Claude 데스크톱을 설치하고 있어요. 설치·동의 화면이 나오면 진행해 주세요.'
  & $winget.Source install --id Anthropic.Claude --exact --source winget --scope user --interactive --no-upgrade
  if ($LASTEXITCODE -ne 0) { throw 'Claude 앱 설치를 마치지 못했어요. 취소·재시작 여부를 확인한 뒤 다시 실행해 주세요.' }
}

function Install-GSCodeClaudePrerequisites([string]$DownloadDirectory, [switch]$IncludeDesktop) {
  if (@(Get-GSCodeMissingTools -Client claude) -contains 'git') {
    Invoke-GSCodeGitInstall
    if (@(Get-GSCodeMissingTools -Client claude) -contains 'git') { throw 'Git 설치 후 실행 파일을 확인하지 못했어요. 다시 로그인한 뒤 시작 도우미를 실행해 주세요.' }
  }
  if (@(Get-GSCodeMissingTools -Client claude) -contains 'claude') {
    Invoke-GSCodeClaudeInstall
    if (@(Get-GSCodeMissingTools -Client claude) -contains 'claude') { throw 'Claude Code 설치 후 실행 파일을 확인하지 못했어요. 다시 실행해 주세요.' }
  }
  if ($IncludeDesktop -and -not (Test-GSCodeClaudeDesktopInstalled)) {
    Invoke-GSCodeClaudeDesktopInstall
    if (-not (Test-GSCodeClaudeDesktopInstalled)) { throw 'Claude 앱 설치 후 실행 등록을 확인하지 못했어요. 다시 로그인한 뒤 실행해 주세요.' }
  }
  Write-Host 'Claude Code와 Git 준비를 마쳤어요. GSCode 설치를 이어갈게요.'
}

function Get-GSCodeDockerState {
  Update-GSCodeToolPath
  $command = Get-Command docker -ErrorAction SilentlyContinue
  if (-not $command) { return [pscustomobject]@{ installed = $false; running = $false } }
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $command.Source
  $start.Arguments = 'info --format {{.ServerVersion}}'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(5000)) { $process.Kill(); return [pscustomobject]@{ installed = $true; running = $false } }
    return [pscustomobject]@{ installed = $true; running = ($process.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($output.Result)) }
  } finally { $process.Dispose() }
}

function Invoke-GSCodeDockerInstall {
  $winget = Get-GSCodeWinget
  Write-Host 'Docker Desktop을 설치해요. 회사의 사용 가능 여부를 확인하고 설치·이용 조건은 직접 동의해 주세요.'
  & $winget.Source install --id Docker.DockerDesktop --exact --source winget --scope user --interactive --no-upgrade
  if ($LASTEXITCODE -eq 3010) { throw 'Docker 설치 뒤 Windows 재시작이 필요해요. 재시작한 뒤 설치 도우미에서 이어가 주세요.' }
  if ($LASTEXITCODE -ne 0) { throw 'Docker 설치를 마치지 못했어요. 설치·조직 정책·Windows 재시작 여부를 확인해 주세요.' }
}

function Start-GSCodeDockerDesktop {
  foreach ($path in @((Join-Path $env:LOCALAPPDATA 'Programs/DockerDesktop/Docker Desktop.exe'), (Join-Path $env:ProgramFiles 'Docker/Docker/Docker Desktop.exe'))) {
    if (Test-Path -LiteralPath $path -PathType Leaf) {
      # 사용자가 약관·WSL 안내를 직접 확인해야 하는 앱 창이다.
      Start-Process -FilePath $path -WindowStyle Normal
      return
    }
  }
  throw 'Docker Desktop 앱을 찾지 못했어요. 공식 설치를 마친 뒤 다시 실행해 주세요.'
}

function Initialize-GSCodeDocker {
  $state = Get-GSCodeDockerState
  if (-not $state.installed) {
    Invoke-GSCodeDockerInstall
    $state = Get-GSCodeDockerState
    if (-not $state.installed) { throw 'Docker 설치 후 실행 파일을 확인하지 못했어요. Windows를 재시작한 뒤 다시 실행해 주세요.' }
  }
  if ($state.running) { Write-Host 'Docker 엔진이 실행 중이에요. 기존 환경을 사용할게요.'; return }
  Start-GSCodeDockerDesktop
  $timer = New-GSCodeDockerTimer
  do {
    Write-Host 'Docker 앱에서 이용 조건과 WSL 안내를 확인해 주세요. 엔진 시작을 기다리고 있어요.'
    Start-Sleep -Seconds 2
    $state = Get-GSCodeDockerState
    if ($state.running) { return }
  } while ($timer.Elapsed.TotalSeconds -lt 60)
  throw 'Docker 엔진이 아직 준비되지 않았어요. 앱의 이용 조건·WSL·재시작 안내를 마친 뒤 설치 도우미에서 이어가 주세요.'
}

function New-GSCodeDockerTimer { return [Diagnostics.Stopwatch]::StartNew() }

Export-ModuleMember -Function *-GSCode*
