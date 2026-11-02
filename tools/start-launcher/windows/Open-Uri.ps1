param([Parameter(ValueFromRemainingArguments = $true)][string[]]$LaunchArguments)
$ErrorActionPreference = 'Stop'
try {
  if ($LaunchArguments.Count -ne 1) { throw '포털에서 기획 시작 버튼을 눌러 주세요.' }
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
  $root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
  $request = Read-GSCodeRequest $LaunchArguments[0]
  if ($request.action -eq 'check') {
    $config = Get-GSCodeConfig $root
    Import-Module (Join-Path $PSScriptRoot 'GSCode.Readiness.psm1') -Force
    Invoke-GSCodeCheckServer $config.portalUrl $request (Get-GSCodeCheckReport)
    return
  }
  if ($request.action -eq 'plan' -and $request.PSObject.Properties['progressPort']) {
    $progress = [pscustomobject]@{ requestId = $request.requestId; client = (Get-GSCodeClient $request); port = $request.progressPort }
    $request.PSObject.Properties.Remove('progressPort')
    $session = Get-GSCodeSession $root $request
    $key = $request.requestId + $(if ($progress.client -eq 'claude') { '-claude' } else { '' })
    $statusPath = Get-GSCodeChildPath (Join-Path $root 'sessions') ($key + '.status.json')
    $config = Get-GSCodeConfig $root
    Import-Module (Join-Path $PSScriptRoot 'GSCode.Readiness.psm1') -Force
    Invoke-GSCodeCheckServer $config.portalUrl $progress $null -TimeoutSeconds 600 -StatusPath $statusPath -OnStart { Start-GSCodeSession $root $session $request.requestId }
    return
  }
  $session = Get-GSCodeSession $root $request
  $null = Start-GSCodeSession $root $session $request.requestId
} catch {
  Add-Type -AssemblyName PresentationFramework
  $null = [System.Windows.MessageBox]::Show($_.Exception.Message, 'GSCode 시작 안내')
  exit 1
}
