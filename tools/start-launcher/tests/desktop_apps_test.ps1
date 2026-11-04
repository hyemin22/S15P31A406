$ErrorActionPreference = 'Stop'
$windows = Join-Path $PSScriptRoot '../windows'
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
function Check([string]$Name, [scriptblock]$Action) { & $Action; Write-Host ('PASS ' + $Name) }

foreach ($client in @('codex','claude')) {
  foreach ($installed in @($true,$false)) {
    Check ($client + ' app package presence without consulting PATH: ' + $installed) {
      $module = Import-Module (Join-Path $windows 'GSCode.Apps.psm1') -Force -PassThru
      $result = & $module {
        param($Client,$Installed)
        $script:installed = $Installed
        function script:Get-AppxPackage { param($Name,$ErrorAction); if ($script:installed) { return [pscustomobject]@{ Name=$Name } } }
        function script:Test-Path { param($LiteralPath,$PathType); return $false }
        function script:Get-Command { throw 'App detection must not search independent CLI commands' }
        return Test-GSCodeDesktopApp $Client
      } $client $installed
      Equal $result $installed
    }
  }
}

Check 'readiness reports desktop apps even when independent CLI is absent' {
  $module = Import-Module (Join-Path $windows 'GSCode.Readiness.psm1') -Force -PassThru
  $result = & $module {
    function script:Test-GSCodeDesktopApp { param($Client); return $true }
    function script:Get-GSCodeWslState { return @{state='ready'} }
    function script:Test-GSCodeCheckCommand {
      param($Name,$Paths)
      if ($Name -in @('codex','claude')) { throw 'Independent CLI probe must not run' }
      return $true
    }
    Get-GSCodeCheckReport
  }
  Equal $result.schemaVersion 2
  Equal $result.tools.codexDesktop 'detected'
  Equal $result.tools.claudeDesktop 'detected'
  Equal $result.tools.wsl 'detected'
  Equal $result.tools.Contains('codexCli') $false
  Equal $result.tools.Contains('claudeCli') $false
}

foreach ($alreadyInstalled in @($true,$false)) {
  Check ('ChatGPT first install or reuse does not require independent CLI: ' + $alreadyInstalled) {
    $module = Import-Module (Join-Path $windows 'GSCode.Prerequisites.psm1') -Force -PassThru
    $result = & $module {
      param($Installed)
      $script:installed = $Installed
      $script:storeRequests = @()
      function script:Get-GSCodeMissingTools { return @() }
      function script:Test-GSCodeDesktopInstalled { return $script:installed }
      function script:Start-Process { param($FilePath,$ErrorAction); $script:storeRequests += $FilePath }
      function script:Wait-GSCodeDesktopInstall { $script:installed=$true; return $true }
      function script:Invoke-WebRequest { throw 'Must not download a CLI installer' }
      Install-GSCodePrerequisites ''
      return [pscustomobject]@{ installed=$script:installed; requests=$script:storeRequests }
    } $alreadyInstalled
    Equal $result.installed $true
    Equal $result.requests.Count ([int](-not $alreadyInstalled))
    if (-not $alreadyInstalled) { Equal $result.requests[0] 'ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS' }
  }
}

foreach ($mode in @('cancel','store-unavailable','not-installed')) {
  Check ('ChatGPT Store failure does not claim success: ' + $mode) {
    $module = Import-Module (Join-Path $windows 'GSCode.Prerequisites.psm1') -Force -PassThru
    $result = & $module {
      param($Mode)
      $script:mode=$Mode; $script:waited=$false
      function script:Get-GSCodeMissingTools { return @() }
      function script:Test-GSCodeDesktopInstalled { return $false }
      function script:Start-Process { param($FilePath,$ErrorAction); if ($script:mode -eq 'store-unavailable') { throw 'fixture-store-failure' } }
      function script:Wait-GSCodeDesktopInstall { $script:waited=$true; return ($script:mode -ne 'cancel') }
      $rejected=$false
      try { Install-GSCodePrerequisites '' } catch { $rejected=$true }
      return [pscustomobject]@{ rejected=$rejected; waited=$script:waited }
    } $mode
    Equal $result.rejected $true
    Equal $result.waited ($mode -ne 'store-unavailable')
  }
}

foreach ($alreadyInstalled in @($true,$false)) {
  Check ('Claude Desktop first install or reuse without independent CLI: ' + $alreadyInstalled) {
    $module = Import-Module (Join-Path $windows 'GSCode.Prerequisites.psm1') -Force -PassThru
    $result = & $module {
      param($Installed)
      $script:installed=$Installed; $script:installs=0
      function script:Get-GSCodeMissingTools { return @() }
      function script:Test-GSCodeClaudeDesktopInstalled { return $script:installed }
      function script:Invoke-GSCodeClaudeDesktopInstall { $script:installs++; $script:installed=$true }
      function script:Invoke-WebRequest { throw 'Must not download independent CLI' }
      Install-GSCodePrerequisites '' -Client claude
      return [pscustomobject]@{ installed=$script:installed; installs=$script:installs }
    } $alreadyInstalled
    Equal $result.installed $true
    Equal $result.installs ([int](-not $alreadyInstalled))
  }
}

Check 'installer and public probes do not install or inspect independent AI CLI' {
  $installer = [IO.File]::ReadAllText((Join-Path $PSScriptRoot '../installer/GSCode-Setup.nsi'))
  foreach ($unexpected in @('DownloadCodex','codexCli','claudeCli','Anthropic.ClaudeCode','codex-install.ps1')) {
    Equal $installer.Contains($unexpected) $false
  }
  $source = [IO.File]::ReadAllText((Join-Path $windows 'GSCode.Prerequisites.psm1'))
  Equal $source.Contains('chatgpt.com/codex/install.ps1') $false
  Equal $source.Contains('Anthropic.ClaudeCode') $false
}
