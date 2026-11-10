$ErrorActionPreference = 'Stop'
$windows = Join-Path $PSScriptRoot '../windows'
Import-Module (Join-Path $windows 'GSCode.Launcher.psm1') -Force
Import-Module (Join-Path $windows 'GSCode.AppSettings.psm1') -Force
Import-Module (Join-Path $windows 'GSCode.SetupConnection.psm1') -Force
function Equal($Actual,$Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
function Check([string]$Name,[scriptblock]$Action) { & $Action; Write-Host ('PASS ' + $Name) }
function Reject([scriptblock]$Action) { $rejected=$false; try { & $Action } catch { $rejected=$true }; Equal $rejected $true }
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-desktop-settings-' + [Guid]::NewGuid().ToString('N'))
$root = Join-Path $fixture 'launcher'
$previousCodexHome=$env:CODEX_HOME; $previousClaudeHome=$env:CLAUDE_CONFIG_DIR
$previousClaudeCache=$env:CLAUDE_CODE_PLUGIN_CACHE_DIR
$env:CODEX_HOME=Join-Path $fixture 'codex'
$env:CLAUDE_CONFIG_DIR=Join-Path $fixture 'claude'
$env:CLAUDE_CODE_PLUGIN_CACHE_DIR=Join-Path $fixture 'claude/plugins'
$utf8=[Text.UTF8Encoding]::new($false)
$url='https://portal.example.org/mcp'
$null=New-Item -ItemType Directory -Path $root,$env:CODEX_HOME,$env:CLAUDE_CONFIG_DIR
$codexConfig=Join-Path $env:CODEX_HOME 'config.toml'
$claudeConfig=Join-Path $env:CLAUDE_CONFIG_DIR '.claude.json'
$claudeSettings=Join-Path $env:CLAUDE_CONFIG_DIR 'settings.json'
try {
  Check 'Codex settings are prepared without invoking an independent CLI' {
    [IO.File]::WriteAllText($codexConfig,"# keep-comment`nmodel = 'keep-model'`n`n[mcp_servers.other]`nurl = 'https://other.example.org/mcp'`n",$utf8)
    Set-GSCodeCodexAppSettings $root $url
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $codexConfig | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Invalid TOML output' }
    Equal $parsed.marketplaces.'gscode-start'.source_type 'local'
    Equal $parsed.marketplaces.'gscode-start'.source ((Join-Path $root 'plugins').Replace('\','/'))
    Equal $parsed.plugins.'gscode@gscode-start'.enabled $true
    Equal $parsed.plugins.'gscode@gscode-start'.mcp_servers.gscode.enabled $false
    Equal $parsed.mcp_servers.'gscode-start'.url $url
    Equal $parsed.mcp_servers.other.url 'https://other.example.org/mcp'
    Equal $parsed.model 'keep-model'
    Equal ([IO.File]::ReadAllText($codexConfig).Contains('# keep-comment')) $true
    $before=[IO.File]::ReadAllText($codexConfig)
    Set-GSCodeCodexAppSettings $root $url
    Equal ([IO.File]::ReadAllText($codexConfig)) $before
  }
  Check 'a different owned marketplace is preserved instead of overwritten' {
    $before=[IO.File]::ReadAllText($codexConfig)
    Reject { Set-GSCodeCodexAppSettings (Join-Path $fixture 'other-launcher') $url }
    Equal ([IO.File]::ReadAllText($codexConfig)) $before
  }
  Check 'indented unrelated TOML tables survive app preparation' {
    $saved=[IO.File]::ReadAllText($codexConfig)
    $market=(Join-Path $root 'plugins').Replace('\','/')
    [IO.File]::WriteAllText($codexConfig,"[marketplaces.gscode-start]`nsource_type='local'`nsource='$market'`n  [mcp_servers.other] # user formatting`nurl='https://other.example.org/mcp'`n",$utf8)
    Set-GSCodeCodexAppSettings $root $url
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $codexConfig | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Invalid TOML output' }
    Equal $parsed.mcp_servers.other.url 'https://other.example.org/mcp'
    [IO.File]::WriteAllText($codexConfig,$saved,$utf8)
  }
  Check 'multiline instructions containing table names remain unchanged' {
    $saved=[IO.File]::ReadAllText($codexConfig)
    $instructions=@'
developer_instructions = """
[marketplaces.gscode-start]
source = 'not-a-real-market'
[mcp_servers.gscode-start]
url = 'https://not-a-real-server.example.org/mcp'
"""
user_instructions = '''
[plugins."gscode@gscode-start"]
enabled = false
'''
'@
    [IO.File]::WriteAllText($codexConfig,($instructions + "`n"),$utf8)
    Set-GSCodeCodexAppSettings $root $url
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $codexConfig | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Invalid TOML output' }
    Equal ($parsed.developer_instructions.Contains('not-a-real-market')) $true
    Equal ($parsed.user_instructions.Contains('enabled = false')) $true
    Equal $parsed.mcp_servers.'gscode-start'.url $url
    Equal ([IO.File]::ReadAllText($codexConfig).StartsWith($instructions)) $true
    [IO.File]::WriteAllText($codexConfig,$saved,$utf8)
  }
  Check 'quoted keys, header comments and final header retain transition consent' {
    $saved=[IO.File]::ReadAllText($codexConfig)
    $styled=@'
  [ 'marketplaces' . "gscode-start" ] # user formatting
source_type = "local"
source = "@MARKET@" # keep same installation
  [ mcp_servers . 'gscode-start' ] # formerly local
url = "http://localhost:8080/mcp" # API endpoint
  [ plugins . 'gscode@gscode-start' ] # final header
'@
    $styled=$styled.Replace('@MARKET@',((Join-Path $root 'plugins').Replace('\','/'))).TrimEnd("`r","`n")
    [IO.File]::WriteAllText($codexConfig,$styled,$utf8)
    Write-GSCodeJson (Join-Path $root 'bundle.json') @{ version='fixture'; launcherVersion='fixture'; portalUrl='https://portal.example.org'; mcpUrl=$url; gitlabUrl='https://git.example.org'; files=@{} }
    Equal (Get-GSCodeSetupConnection $root $root 'codex').changes.Count 1
    Set-GSCodeCodexAppSettings $root $url
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $codexConfig | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Invalid TOML output' }
    Equal $parsed.plugins.'gscode@gscode-start'.enabled $true
    Equal (Get-GSCodeSetupConnection $root $root 'codex').changes.Count 0
    [IO.File]::WriteAllText($codexConfig,$saved,$utf8)
  }
  Check 'unsupported inline or dotted owned settings are preserved and rejected' {
    $saved=[IO.File]::ReadAllText($codexConfig)
    foreach ($text in @('mcp_servers.gscode-start.url = "http://localhost:8080/mcp"', "[mcp_servers]`ngscode-start = {url = 'http://localhost:8080/mcp'}")) {
      [IO.File]::WriteAllText($codexConfig,$text,$utf8)
      Reject { Get-GSCodeSetupConnection $root $root 'codex' }
      Equal ([IO.File]::ReadAllText($codexConfig)) $text
    }
    [IO.File]::WriteAllText($codexConfig,$saved,$utf8)
  }
  Check 'nested arrays cannot be mistaken for unrelated or owned table boundaries' {
    $saved=[IO.File]::ReadAllText($codexConfig)
    $arrays=@'
custom_values = [
  ["marketplaces"],
  ["plugins"]
]
[plugins."gscode@gscode-start"]
enabled = true
custom_values = [
  ["mcp_servers"]
]
  [mcp_servers.other] # keep this table
url = 'https://other.example.org/mcp'
'@
    [IO.File]::WriteAllText($codexConfig,$arrays,$utf8)
    Set-GSCodeCodexAppSettings $root $url
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $codexConfig | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Invalid TOML output' }
    Equal $parsed.custom_values[0][0] 'marketplaces'
    Equal $parsed.custom_values[1][0] 'plugins'
    Equal $parsed.mcp_servers.other.url 'https://other.example.org/mcp'
    [IO.File]::WriteAllText($codexConfig,$saved,$utf8)
  }
  Check 'Claude Desktop declarations preserve unrelated settings and login information' {
    [IO.File]::WriteAllText($claudeConfig,'{"oauthAccount":{"fixture":"preserve"},"mcpServers":{"other":{"type":"http","url":"https://other.example.org/mcp"}}}',$utf8)
    [IO.File]::WriteAllText($claudeSettings,'{"env":{"KEEP":"preserve"},"enabledPlugins":{"other@other":true}}',$utf8)
    Set-GSCodeClaudeAppSettings $root $url
    $config=Get-Content -LiteralPath $claudeConfig -Raw -Encoding UTF8 | ConvertFrom-Json
    $settings=Get-Content -LiteralPath $claudeSettings -Raw -Encoding UTF8 | ConvertFrom-Json
    Equal $config.oauthAccount.fixture 'preserve'
    Equal $config.mcpServers.other.url 'https://other.example.org/mcp'
    Equal $config.mcpServers.'gscode-start-claude'.url $url
    Equal $settings.enabledPlugins.'gscode@gscode-start-claude' $true
    Equal $settings.enabledPlugins.'other@other' $true
    Equal $settings.extraKnownMarketplaces.'gscode-start-claude'.source.source 'directory'
    Equal $settings.pluginConfigs.'gscode@gscode-start-claude'.options.server_url $url
    Equal $settings.env.KEEP 'preserve'
    $before=[IO.File]::ReadAllText($claudeSettings)
    Set-GSCodeClaudeAppSettings $root $url
    Equal ([IO.File]::ReadAllText($claudeSettings)) $before
  }
  Check 'Claude case-distinct project paths survive preparation, connection changes and rollback' {
    $savedConfig=[IO.File]::ReadAllText($claudeConfig)
    $savedSettings=[IO.File]::ReadAllText($claudeSettings)
    try {
      $original='{"projects":{"C:/Example/Work":{"trusted":true,"items":[]},"c:/Example/Work":{"trusted":false,"items":[null]}},"oauthAccount":{"fixture":"preserve"},"Count":9007199254740993,"mcpServers":{"other":{"type":"http","url":"https://other.example.org/mcp"}}}'
      [IO.File]::WriteAllText($claudeConfig,$original,$utf8)
      Set-GSCodeClaudeAppSettings $root $url
      $parsed=ConvertFrom-GSCodeSetupJson ([IO.File]::ReadAllText($claudeConfig))
      Equal $parsed['projects'].get_Count() 2
      Equal $parsed['projects']['C:/Example/Work']['trusted'] $true
      Equal $parsed['projects']['c:/Example/Work']['trusted'] $false
      Equal $parsed['projects']['C:/Example/Work']['items'].Length 0
      Equal $parsed['projects']['c:/Example/Work']['items'].Length 1
      Equal $parsed['Count'] 9007199254740993
      Equal $parsed['oauthAccount']['fixture'] 'preserve'
      Write-GSCodeJson (Join-Path $root 'bundle.json') @{ version='fixture'; portalUrl='https://portal.example.org'; mcpUrl=$url; gitlabUrl='https://git.example.org' }
      Equal (Get-GSCodeSetupConnection $root $root 'claude').changes.Count 0
      $next='https://next.example.org/mcp'
      Write-GSCodeJson (Join-Path $root 'bundle.json') @{ version='fixture'; portalUrl='https://portal.example.org'; mcpUrl=$next; gitlabUrl='https://git.example.org' }
      $transaction=Join-Path $fixture 'case-sensitive-transaction'
      Start-GSCodeSetupConnection $root $root 'claude' $transaction -AllowConnectionChange
      Set-GSCodeSetupConnection $root 'claude' $transaction
      Set-GSCodeClaudeAppSettings $root $next
      Save-GSCodeSetupCheckpoint $transaction 'claude'
      $parsed=ConvertFrom-GSCodeSetupJson ([IO.File]::ReadAllText($claudeConfig))
      $parsed['projects']['c:/Example/Work']['userEdit']='preserve concurrent edit'
      Write-GSCodeJson $claudeConfig $parsed
      Restore-GSCodeSetupConnection $transaction
      $restored=ConvertFrom-GSCodeSetupJson ([IO.File]::ReadAllText($claudeConfig))
      Equal $restored['projects'].get_Count() 2
      Equal $restored['projects']['C:/Example/Work']['trusted'] $true
      Equal $restored['projects']['c:/Example/Work']['userEdit'] 'preserve concurrent edit'
      Equal $restored['mcpServers']['gscode-start-claude']['url'] $url
      Equal $restored['mcpServers']['other']['url'] 'https://other.example.org/mcp'
    } finally {
      [IO.File]::WriteAllText($claudeConfig,$savedConfig,$utf8)
      [IO.File]::WriteAllText($claudeSettings,$savedSettings,$utf8)
    }
  }
  Check 'invalid Claude settings fail before modifying the MCP file' {
    $before=[IO.File]::ReadAllText($claudeConfig)
    $saved=[IO.File]::ReadAllText($claudeSettings)
    [IO.File]::WriteAllText($claudeSettings,'{"invalid":',$utf8)
    Reject { Set-GSCodeClaudeAppSettings $root $url }
    Equal ([IO.File]::ReadAllText($claudeConfig)) $before
    [IO.File]::WriteAllText($claudeSettings,$saved,$utf8)
  }
  Check 'existing rollback restores the new app declarations and preserves other changes' {
    Write-GSCodeJson (Join-Path $root 'bundle.json') @{ version='fixture'; launcherVersion='fixture'; portalUrl='https://portal.example.org'; mcpUrl=$url; gitlabUrl='https://git.example.org'; files=@{} }
    $nextUrl='https://next.example.org/mcp'
    Write-GSCodeJson (Join-Path $root 'bundle.json') @{ version='fixture'; launcherVersion='fixture'; portalUrl='https://next.example.org'; mcpUrl=$nextUrl; gitlabUrl='https://git.example.org'; files=@{} }
    $transaction=Join-Path $fixture 'transaction'
    Start-GSCodeSetupConnection $root $root 'codex,claude' $transaction -AllowConnectionChange
    Set-GSCodeSetupConnection $root 'codex' $transaction
    Set-GSCodeCodexAppSettings $root $nextUrl
    Save-GSCodeSetupCheckpoint $transaction 'codex'
    Set-GSCodeSetupConnection $root 'claude' $transaction
    Equal (Get-GSCodeSetupConnection $root $root 'claude').changes.Count 0
    Set-GSCodeClaudeAppSettings $root $nextUrl
    Save-GSCodeSetupCheckpoint $transaction 'claude'
    [IO.File]::AppendAllText($codexConfig,"`n[mcp_servers.concurrent]`n# unrelated concurrent comment`nurl='https://other.example.org/mcp'`n",$utf8)
    $settings=Get-Content -LiteralPath $claudeSettings -Raw -Encoding UTF8 | ConvertFrom-Json
    $settings.env.KEEP='concurrent'
    Write-GSCodeJson $claudeSettings $settings
    Restore-GSCodeSetupConnection $transaction
    Equal ([IO.File]::ReadAllText($codexConfig).Contains('unrelated concurrent comment')) $true
    $settings=Get-Content -LiteralPath $claudeSettings -Raw -Encoding UTF8 | ConvertFrom-Json
    Equal $settings.env.KEEP 'concurrent'
    Equal $settings.pluginConfigs.'gscode@gscode-start-claude'.options.server_url $url
    $config=Get-Content -LiteralPath $claudeConfig -Raw -Encoding UTF8 | ConvertFrom-Json
    Equal $config.mcpServers.'gscode-start-claude'.url $url
  }
} finally {
  $env:CODEX_HOME=$previousCodexHome; $env:CLAUDE_CONFIG_DIR=$previousClaudeHome
  $env:CLAUDE_CODE_PLUGIN_CACHE_DIR=$previousClaudeCache
}
Write-Host ('Fixture: ' + $fixture)
