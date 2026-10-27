param([ValidateSet('codex', 'claude')][string]$Client)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
try {
  $sourceRoot = Split-Path -Parent $PSScriptRoot
  Write-Host 'GSCode 설치 파일을 확인하고 있어요.'
  $config = Assert-GSCodeBundle $sourceRoot
  $options = Get-GSCodeInstallSettings $config $Client
  $selectedClient = $options.client
  $installRoot = Assert-GSCodeDirectory (Join-Path $env:LOCALAPPDATA 'GSCode')
  $oldConfigPath = Join-Path $installRoot 'bundle.json'
  if (Test-Path -LiteralPath $oldConfigPath) {
    $old = Get-GSCodeConfig $installRoot
    if ($old.mcpUrl -ne $config.mcpUrl) { throw '다른 GSCode 서버의 도우미가 설치되어 있어요. 담당자에게 연결 주소를 확인해 주세요.' }
  }
  $registryRoot = 'HKCU:\Software\Classes\gscode'
  if (Test-Path -LiteralPath $registryRoot) {
    $owner = (Get-ItemProperty -LiteralPath $registryRoot -ErrorAction Stop).GSCodeOwner
    if ($owner -ne $installRoot) { throw '다른 프로그램이 GSCode 실행 주소를 사용하고 있어요. 담당자에게 문의해 주세요.' }
  }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1') -Force
  Install-GSCodePrerequisites (Join-Path $installRoot 'downloads') -IncludeDesktop -Client $selectedClient -IncludeDocker:$options.includeDocker
  # manifest에 있는 관리 파일만 복사한다. workspaces/projects와 사용자 Codex 설정은 복사·삭제하지 않는다.
  foreach ($entry in $config.files.PSObject.Properties) {
    $target = Get-GSCodeChildPath $installRoot $entry.Name
    $null = Assert-GSCodeDirectory ([IO.Path]::GetDirectoryName($target))
    if ((Test-Path -LiteralPath $target) -and ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '설치 위치에 연결 파일이 있어요.' }
    $sourcePath = [IO.Path]::GetFullPath((Join-Path $sourceRoot $entry.Name))
    if ($sourcePath -ne $target) { [IO.File]::Copy($sourcePath, $target, $true) }
  }
  [IO.File]::WriteAllText($oldConfigPath, ($config | ConvertTo-Json -Depth 20), [Text.UTF8Encoding]::new($false))
  Import-Module (Join-Path $installRoot 'windows/GSCode.Launcher.psm1') -Force
  Write-Host 'GSCode 플러그인과 AI 연결을 준비하고 있어요.'
  if ($selectedClient -eq 'claude') {
    Import-Module (Join-Path $installRoot 'windows/GSCode.Claude.psm1') -Force
    Set-GSCodeClaudeLocalCa $installRoot
    $null = Initialize-GSCodeClaude $installRoot
  } else {
    Set-GSCodeLocalCa $installRoot
    Import-Module (Join-Path $installRoot 'windows/GSCode.Desktop.psm1') -Force
    $null = Set-GSCodeDesktopLocalCa $installRoot
    $null = Initialize-GSCodeCodex $installRoot
  }
  $null = New-Item -Path $registryRoot -Force
  Set-Item -LiteralPath $registryRoot -Value 'URL:GSCode'
  $null = New-ItemProperty -LiteralPath $registryRoot -Name 'URL Protocol' -Value '' -PropertyType String -Force
  $null = New-ItemProperty -LiteralPath $registryRoot -Name 'GSCodeOwner' -Value $installRoot -PropertyType String -Force
  $commandKey = Join-Path $registryRoot 'shell\open\command'
  $null = New-Item -Path $commandKey -Force
  $handler = Join-Path $installRoot 'windows\Open-Uri.ps1'
  $powerShellPath = Join-Path $PSHOME 'powershell.exe'
  Set-Item -LiteralPath $commandKey -Value ('"' + $powerShellPath + '" -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + $handler + '" "%1"')
  Write-Host '선택한 AI 앱이 열려 있다면 완전히 종료한 뒤 다시 열어 주세요. GSCode 연결 설정을 준비했어요.'
  Write-Host '설치를 마쳤어요. 포털의 기획 시작 버튼을 눌러 주세요.' -ForegroundColor Green
  $null = Read-Host 'Enter를 누르면 닫습니다'
} catch {
  Write-Host $_.Exception.Message -ForegroundColor Red
  exit 1
}
