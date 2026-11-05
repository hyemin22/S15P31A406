Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Apps.psm1')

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
    (Join-Path $env:LOCALAPPDATA 'Programs/Git/cmd'),
    (Join-Path $env:ProgramFiles 'Git/cmd'),
    (Join-Path $env:LOCALAPPDATA 'Microsoft/WindowsApps'),
    (Join-Path $env:LOCALAPPDATA 'Programs/DockerDesktop/resources/bin'),
    (Join-Path $env:ProgramFiles 'Docker/Docker/resources/bin')
  )
  foreach ($part in $knownBins) {
    if ($parts -contains $part) { continue }
    try { if (Test-Path -LiteralPath $part -PathType Container -ErrorAction Stop) { $parts += $part } }
    catch { continue } # 선택적 PATH 보완 경로의 접근 제한으로 앱 실행을 막지 않는다.
  }
  $env:Path = $parts -join ';'
}

function Get-GSCodeMissingTools([ValidateSet('codex', 'claude')][string]$Client = 'codex') {
  Update-GSCodeToolPath
  $missing = @()
  if (-not (Get-Command git -ErrorAction SilentlyContinue)) { $missing += 'git' }
  $desktop = if ($Client -eq 'claude') { Test-GSCodeClaudeDesktopInstalled } else { Test-GSCodeDesktopInstalled }
  if (-not $desktop) { $missing += $Client + 'Desktop' }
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
  return Test-GSCodeDesktopApp 'codex'
}

function Invoke-GSCodeDesktopInstall {
  $winget = Get-GSCodeWinget
  Write-Host 'ChatGPT를 설치하고 있어요. 열린 설치 창에서 Microsoft Store 약관·동의를 진행해 주세요.'
  # Store 약관 입력을 숨기지 않고, user/machine 범위를 강제하지 않는다.
  try {
    $process = Start-Process -FilePath $winget.Source -ArgumentList 'install --id 9PLM9XGG6VKS --exact --source msstore --no-upgrade' -WindowStyle Normal -Wait -PassThru
  } catch {
    throw 'ChatGPT 설치를 실행하지 못했어요. Windows 앱 설치 관리자의 실행 상태를 확인한 뒤 다시 실행해 주세요.'
  }
  try {
    if ($process.ExitCode -eq 3010) { throw 'ChatGPT 설치 후 Windows 재시작이 필요해요. 재시작한 뒤 설치를 다시 실행해 주세요.' }
    if ($process.ExitCode -ne 0) { throw 'ChatGPT 설치가 취소되었거나 완료되지 않았어요. 설치 창의 안내와 Microsoft Store 연결 상태를 확인한 뒤 다시 실행해 주세요.' }
  } finally { $process.Dispose() }
}

function Install-GSCodePrerequisites([string]$DownloadDirectory, [switch]$IncludeDesktop, [ValidateSet('codex', 'claude')][string]$Client = 'codex', [switch]$IncludeDocker) {
  if ($Client -eq 'claude') {
    Install-GSCodeClaudePrerequisites $DownloadDirectory -IncludeDesktop
    if ($IncludeDocker) { Initialize-GSCodeDocker }
    return
  }
  if (@(Get-GSCodeMissingTools) -contains 'git') {
    Invoke-GSCodeGitInstall
    if (@(Get-GSCodeMissingTools) -contains 'git') { throw 'Git 설치 후 실행 파일을 확인하지 못했어요. PC를 다시 로그인한 뒤 시작 도우미를 실행해 주세요.' }
  }
  if (-not (Test-GSCodeDesktopInstalled)) {
    Invoke-GSCodeDesktopInstall
    if (-not (Test-GSCodeDesktopInstalled)) { throw 'ChatGPT 앱 설치를 확인하지 못했어요. Microsoft Store 설치를 마친 뒤 다시 실행해 주세요.' }
  }
  Write-Host 'ChatGPT 앱과 Git 준비를 마쳤어요. GSCode 설치를 이어갈게요.' -ForegroundColor Green
  if ($IncludeDocker) { Initialize-GSCodeDocker }
}

function Test-GSCodeClaudeDesktopInstalled {
  return Test-GSCodeDesktopApp 'claude'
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
  if (-not (Test-GSCodeClaudeDesktopInstalled)) {
    Invoke-GSCodeClaudeDesktopInstall
    if (-not (Test-GSCodeClaudeDesktopInstalled)) { throw 'Claude 앱 설치 후 실행 등록을 확인하지 못했어요. 다시 로그인한 뒤 실행해 주세요.' }
  }
  Write-Host 'Claude 앱과 Git 준비를 마쳤어요. GSCode 설치를 이어갈게요.'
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
  # WinGet은 Docker의 machine 설치기만 제공한다. 약관 자동 동의가 포함된 기본 인수는 대체한다.
  & $winget.Source install --id Docker.DockerDesktop --exact --source winget --scope machine --interactive --no-upgrade --override 'install --backend=wsl-2 --no-windows-containers'
  if ($LASTEXITCODE -eq 3010) { throw 'Docker 설치 뒤 Windows 재시작이 필요해요. 재시작한 뒤 설치 도우미에서 이어가 주세요.' }
  if ($LASTEXITCODE -in @(-1978335216, 2316632080)) { throw 'Docker에 맞는 설치 파일을 찾지 못했어요 (0x8A150010). 최신 시작 도우미와 지원 Windows·CPU 종류를 확인해 주세요.' }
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
