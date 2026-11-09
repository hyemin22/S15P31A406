Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Setup.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')

function Get-GSCodeSetupResumePaths([string]$ResumeRoot) {
  $root = Assert-GSCodeSetupPath $ResumeRoot
  $exe = Assert-GSCodeSetupPath (Join-Path $root 'GSCode-Setup.exe')
  $state = Assert-GSCodeSetupPath (Join-Path $root 'resume.json')
  $command = '"' + $exe + '" /RESUME'
  # RunOnce 명령은 Windows 계약상 260자를 넘을 수 없다.
  if ($command.Length -gt 260) { throw 'GSSETUP: 설치 재개 파일의 경로가 너무 길어요.' }
  return @{ root = $root; exe = $exe; state = $state; command = $command }
}

function Write-GSCodeSetupResumeResult([string]$Path, $Values) {
  $lines = @('[resume]')
  foreach ($entry in $Values.GetEnumerator()) {
    if ([string]$entry.Value -match '[\r\n]') { throw '설치 재개 값이 올바르지 않아요.' }
    $lines += $entry.Key + '=' + [string]$entry.Value
  }
  [IO.File]::WriteAllLines($Path, $lines, [Text.Encoding]::Unicode)
}

function Set-GSCodeSetupResumeShortcut([string]$Exe, [string]$ShortcutPath, [switch]$Remove) {
  if (-not $ShortcutPath) { return }
  $path = Assert-GSCodeSetupPath $ShortcutPath
  if ([IO.Path]::GetExtension($path) -ine '.lnk') { throw '설치 재개 바로가기 경로를 확인해 주세요.' }
  $exists = Test-Path -LiteralPath $path
  if ($Remove -and -not $exists) { return }
  $shell = New-Object -ComObject WScript.Shell
  try {
    $shortcut = $shell.CreateShortcut($path)
    try {
      # 사용자가 같은 이름으로 만든 바로가기를 덮어쓰거나 삭제하지 않는다.
      if ($exists -and ($shortcut.TargetPath -ine $Exe -or $shortcut.Arguments -cne '/RESUME')) {
        if ($Remove) { return }
        throw '같은 이름의 다른 바로가기가 있어 설치 재개 바로가기를 만들지 못했어요.'
      }
      if ($Remove) { Remove-Item -LiteralPath $path -Force; return }
      $shortcut.TargetPath = $Exe
      $shortcut.Arguments = '/RESUME'
      $shortcut.WorkingDirectory = Split-Path -Parent $Exe
      $shortcut.Description = 'Windows 재시작 후 선택한 AI 도구와 설치 위치로 GSCode 설치를 계속합니다.'
      $shortcut.Save()
    } finally { if ($shortcut) { $null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shortcut) } }
  } finally { $null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shell) }
}

function Save-GSCodeSetupResume([string]$SetupExe, [string]$InstallRoot, [string]$Clients, [string]$ResumeRoot, [string]$ResultPath, [string]$ShortcutPath) {
  $paths = Get-GSCodeSetupResumePaths $ResumeRoot
  $source = Assert-GSCodeSetupPath $SetupExe
  $target = Assert-GSCodeSetupPath $InstallRoot
  $selected = @($Clients.Split(',') | Sort-Object -Unique)
  if (-not $selected.Count -or @($selected | Where-Object { $_ -notin @('codex', 'claude') }).Count) { throw '설치 재개할 AI 도구를 확인해 주세요.' }
  if (-not (Test-Path -LiteralPath $source -PathType Leaf) -or [IO.Path]::GetExtension($source) -ine '.exe') { throw '설치 재개할 EXE를 확인해 주세요.' }
  $hash = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.ToLowerInvariant()
  $null = [IO.Directory]::CreateDirectory($paths.root)
  if ($source -ine $paths.exe) {
    $temp = Join-Path $paths.root ([Guid]::NewGuid().ToString('N') + '.tmp')
    try {
      [IO.File]::Copy($source, $temp)
      if ((Get-FileHash -LiteralPath $temp -Algorithm SHA256).Hash.ToLowerInvariant() -cne $hash) { throw '설치 재개 파일이 손상되었어요.' }
      Move-Item -LiteralPath $temp -Destination $paths.exe -Force
    } finally {
      if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force }
    }
  }
  Write-GSCodeJson $paths.state @{ formatVersion = 1; installRoot = $target; clients = $selected; sha256 = $hash }
  Set-GSCodeSetupResumeShortcut $paths.exe $ShortcutPath
  Write-GSCodeSetupResumeResult $ResultPath @{ command = $paths.command }
}

function Read-GSCodeSetupResume([string]$SetupExe, [string]$ResumeRoot, [string]$ResultPath) {
  $paths = Get-GSCodeSetupResumePaths $ResumeRoot
  if ((Assert-GSCodeSetupPath $SetupExe) -ine $paths.exe) { throw 'GSSETUP: 보관한 설치 파일에서만 설치를 재개할 수 있어요.' }
  $state = Get-Content -LiteralPath $paths.state -Raw -Encoding UTF8 | ConvertFrom-Json
  if ($state.formatVersion -ne 1 -or $state.sha256 -cnotmatch '^[a-f0-9]{64}$' -or
      (Get-FileHash -LiteralPath $paths.exe -Algorithm SHA256).Hash.ToLowerInvariant() -cne $state.sha256) { throw 'GSSETUP: 설치 재개 정보가 손상되었어요. 내려받은 설치 파일을 다시 실행해 주세요.' }
  $target = Assert-GSCodeSetupPath ([string]$state.installRoot)
  $selected = @($state.clients)
  if (-not $selected.Count -or @($selected | Where-Object { $_ -notin @('codex', 'claude') }).Count) { throw '설치 재개할 AI 도구를 확인해 주세요.' }
  Write-GSCodeSetupResumeResult $ResultPath @{ installRoot = $target; clients = (($selected | Sort-Object -Unique) -join ',') }
}

function Remove-GSCodeSetupResume([string]$ResumeRoot, [string]$ShortcutPath) {
  $paths = Get-GSCodeSetupResumePaths $ResumeRoot
  Set-GSCodeSetupResumeShortcut $paths.exe $ShortcutPath -Remove
  if (Test-Path -LiteralPath $paths.state) { Remove-Item -LiteralPath $paths.state -Force }
  # 현재 실행 중인 EXE는 Windows가 잠글 수 있다. 재개 등록·상태는 지우고 캐시 삭제만 다음 실행에 맡긴다.
  if (Test-Path -LiteralPath $paths.exe) { Remove-Item -LiteralPath $paths.exe -Force -ErrorAction SilentlyContinue }
}

Export-ModuleMember -Function Save-GSCodeSetupResume, Read-GSCodeSetupResume, Remove-GSCodeSetupResume
