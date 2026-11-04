$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.SetupConnection.psm1') -Force
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.SetupState.psm1')
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-state-' + [Guid]::NewGuid().ToString('N'))
$previous = @{}
foreach ($key in @('CODEX_HOME','CLAUDE_CONFIG_DIR','CLAUDE_CODE_PLUGIN_CACHE_DIR')) { $previous[$key] = [Environment]::GetEnvironmentVariable($key) }
function Check($Value, [string]$Message) { if (-not $Value) { throw $Message } }
function Reject([scriptblock]$Action) { $failed=$false; try { & $Action } catch { $failed=$true }; Check $failed 'Expected safe rejection' }
function New-Case([string]$Name) {
  $scope = Join-Path $fixture $Name
  $source=Join-Path $scope 'source'; $root=Join-Path $scope 'GSCode'
  $env:CODEX_HOME=Join-Path $scope 'codex'; $env:CLAUDE_CONFIG_DIR=Join-Path $scope 'claude'; $env:CLAUDE_CODE_PLUGIN_CACHE_DIR=Join-Path $env:CLAUDE_CONFIG_DIR 'plugins'
  $null=New-Item -ItemType Directory -Force $source,$root,$env:CODEX_HOME,$env:CLAUDE_CONFIG_DIR,$env:CLAUDE_CODE_PLUGIN_CACHE_DIR
  [IO.File]::WriteAllText((Join-Path $source 'bundle.json'), '{"portalUrl":"https://new.example.org","mcpUrl":"https://new.example.org/mcp","gitlabUrl":"https://git.example.org"}')
  return @{source=$source;root=$root;transaction=(Join-Path $scope 'transaction');codex=(Join-Path $env:CODEX_HOME 'config.toml');claude=(Join-Path $env:CLAUDE_CONFIG_DIR '.claude.json');settings=(Join-Path $env:CLAUDE_CONFIG_DIR 'settings.json')}
}
try {
  $case=New-Case 'plugin-only'
  [IO.File]::WriteAllText($case.settings, '{"pluginConfigs":{"gscode@gscode-start-claude":{"options":{"server_url":"http://localhost:8080/mcp"}}}}')
  Check ((Get-GSCodeSetupConnection $case.source $case.root 'claude').changes.Count -eq 1) 'Plugin-only transition was ignored'
  Reject { Start-GSCodeSetupConnection $case.source $case.root 'claude' $case.transaction }
  Start-GSCodeSetupConnection $case.source $case.root 'claude' $case.transaction -AllowConnectionChange
  Write-Host 'PASS plugin-only residual settings require consent'

  $case=New-Case 'url-case'
  [IO.File]::WriteAllText($case.codex, "[mcp_servers.gscode-start]`nurl = `"https://new.example.org/MCP`"`n")
  Check ((Get-GSCodeSetupConnection $case.source $case.root 'codex').changes.Count -eq 1) 'URL path case ignored'
  Reject { Start-GSCodeSetupConnection $case.source $case.root 'codex' $case.transaction }
  [IO.File]::WriteAllText($case.codex, "[mcp_servers.gscode-start]`nurl = `"https://NEW.EXAMPLE.ORG/mcp`"`n")
  Check ((Get-GSCodeSetupConnection $case.source $case.root 'codex').changes.Count -eq 0) 'Host case caused false transition'
  Write-Host 'PASS endpoint path is case sensitive, host is case insensitive'

  $case=New-Case 'concurrent-settings'
  $original="# preserve`n[mcp_servers.gscode-start]`nurl = `"http://localhost:8080/mcp`"`n"
  [IO.File]::WriteAllText($case.codex,$original)
  [IO.File]::WriteAllText($case.claude,'{"mcpServers":{"gscode-start-claude":{"type":"http","url":"http://localhost:8080/mcp"}},"emptyUserObject":{}}')
  Start-GSCodeSetupConnection $case.source $case.root 'codex,claude' $case.transaction -AllowConnectionChange
  [IO.File]::WriteAllText($case.codex,$original.Replace('http://localhost:8080/mcp','https://new.example.org/mcp'))
  [IO.File]::WriteAllText($case.claude,'{"mcpServers":{"gscode-start-claude":{"type":"http","url":"https://new.example.org/mcp"}},"emptyUserObject":{}}')
  Save-GSCodeSetupCheckpoint $case.transaction 'codex'; Save-GSCodeSetupCheckpoint $case.transaction 'claude'
  [IO.File]::AppendAllText($case.codex,"`n[mcp_servers.other]`nurl = `"https://other.example.org/mcp`"`n")
  $json=Get-Content -Raw $case.claude | ConvertFrom-Json
  $json | Add-Member -NotePropertyName 'newUserObject' -NotePropertyValue ([pscustomobject]@{})
  $json.mcpServers | Add-Member -NotePropertyName 'other' -NotePropertyValue @{type='http';url='https://other.example.org/mcp'}
  [IO.File]::WriteAllText($case.claude,($json | ConvertTo-Json -Depth 100))
  Restore-GSCodeSetupConnection $case.transaction
  Check ([IO.File]::ReadAllText($case.codex).Contains('[mcp_servers.other]')) 'Unrelated TOML lost'
  Check ([IO.File]::ReadAllText($case.codex).Contains('http://localhost:8080/mcp')) 'Owned TOML not restored'
  $json=Get-Content -Raw $case.claude | ConvertFrom-Json
  Check ($json.mcpServers.other.url -ceq 'https://other.example.org/mcp') 'Unrelated JSON lost'
  Check ($json.mcpServers.'gscode-start-claude'.url -ceq 'http://localhost:8080/mcp') 'Owned JSON not restored'
  Check ($null -ne $json.PSObject.Properties['newUserObject'] -and $null -ne $json.PSObject.Properties['emptyUserObject']) 'User empty objects lost'
  Restore-GSCodeSetupConnection $case.transaction
  Write-Host 'PASS selective and repeatable rollback preserves concurrent unrelated settings'

  $case=New-Case 'owned-conflict'
  [IO.File]::WriteAllText($case.codex,$original)
  Start-GSCodeSetupConnection $case.source $case.root 'codex' $case.transaction -AllowConnectionChange
  [IO.File]::WriteAllText($case.codex,$original.Replace('http://localhost:8080/mcp','https://third.example.org/mcp'))
  Reject { Restore-GSCodeSetupConnection $case.transaction }
  Check ([IO.File]::ReadAllText($case.codex).Contains('third.example.org')) 'Owned conflict overwritten'
  Write-Host 'PASS conflicting owned settings are retained for recovery'

  foreach ($mode in @('missing','corrupt')) {
    $case=New-Case $mode
    [IO.File]::WriteAllText($case.codex,$original)
    Start-GSCodeSetupConnection $case.source $case.root 'codex' $case.transaction -AllowConnectionChange
    $saved=Join-Path $case.transaction '0'
    if ($mode -eq 'missing') { Remove-Item -LiteralPath $saved } else { [IO.File]::WriteAllText($saved,'corrupt') }
    Reject { Restore-GSCodeSetupConnection $case.transaction }
    Check ([IO.File]::ReadAllText($case.codex) -ceq $original) 'Bad backup destroyed current file'
  }
  Write-Host 'PASS all backups validated before current files change'

  $case=New-Case 'replacement-failure'
  [IO.File]::WriteAllText($case.codex,$original)
  Start-GSCodeSetupConnection $case.source $case.root 'codex' $case.transaction -AllowConnectionChange
  $installed=$original.Replace('http://localhost:8080/mcp','https://new.example.org/mcp')
  [IO.File]::WriteAllText($case.codex,$installed); Save-GSCodeSetupCheckpoint $case.transaction 'codex'
  $lock=[IO.File]::Open($case.codex,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
  try { Reject { Restore-GSCodeSetupConnection $case.transaction } } finally { $lock.Dispose() }
  Check ([IO.File]::ReadAllText($case.codex) -ceq $installed) 'Failed replacement removed current file'
  Restore-GSCodeSetupConnection $case.transaction
  Check ([IO.File]::ReadAllText($case.codex) -ceq $original) 'Retry did not restore original'
  Write-Host 'PASS replacement failure retains file; retry restores it'
  $entry=[pscustomobject]@{kind='dotenv';keys=@('CODEX_CA_CERTIFICATE')}
  $content=Get-GSCodeSetupRollbackContent $entry "OTHER=old`nCODEX_CA_CERTIFICATE=old-ca`n" "OTHER=old`nCODEX_CA_CERTIFICATE=new-ca`n" "OTHER=new-user-value`nCODEX_CA_CERTIFICATE=new-ca`n"
  Check ($content.Contains('OTHER=new-user-value') -and $content.Contains('CODEX_CA_CERTIFICATE=old-ca')) 'Unrelated dotenv changed'
  $entry=[pscustomobject]@{kind='json';keys=@(,@('gscode'))}
  $content=Get-GSCodeSetupRollbackContent $entry '{}' '{"gscode":{"enabled":true}}' '{"GSCODE":{"user":true}}'
  Check ($content.Contains('GSCODE')) 'Case-sensitive JSON key changed'
  Write-Host 'PASS dotenv user changes and case-sensitive JSON keys preserved'
  Write-Host ('Fixture: '+$fixture)
} finally { foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key,$previous[$key]) } }
