param([Parameter(ValueFromRemainingArguments = $true)][string[]]$LaunchArguments)
$ErrorActionPreference = 'Stop'
try {
  if ($LaunchArguments.Count -ne 1) { throw '포털에서 기획 시작 버튼을 눌러 주세요.' }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
  $root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
  $request = Read-GSCodeRequest $LaunchArguments[0]
  $session = Get-GSCodeSession $root $request
  $null = Start-GSCodeSession $root $session $request.requestId
} catch {
  Add-Type -AssemblyName PresentationFramework
  $null = [System.Windows.MessageBox]::Show($_.Exception.Message, 'GSCode 시작 안내')
  exit 1
}
