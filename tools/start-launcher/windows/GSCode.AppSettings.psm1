Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupState.psm1')

function Assert-GSCodeAppSettingsPath([string]$Path) {
  $cursor = [IO.Path]::GetFullPath($Path)
  while ($cursor) {
    if ((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
      throw 'GSSETUP: AI 설정 경로에 연결 파일이 있습니다. 기존 설정을 유지했습니다.'
    }
    $parent = [IO.Directory]::GetParent($cursor)
    if ($null -eq $parent) { break }
    $cursor = $parent.FullName
  }
}

function Read-GSCodeAppSettingsJson([string]$Path) {
  Assert-GSCodeAppSettingsPath $Path
  if (-not (Test-Path -LiteralPath $Path)) { return [pscustomobject]@{} }
  try { $value = ConvertFrom-GSCodeSetupJson ([IO.File]::ReadAllText($Path)) } catch { throw 'GSSETUP: AI 설정 JSON을 읽지 못했습니다. 기존 파일의 형식과 접근 권한을 확인해 주세요.' }
  if ($value -isnot [Collections.IDictionary]) { throw 'GSSETUP: AI 설정은 JSON 객체여야 합니다. 기존 파일은 유지했습니다.' }
  return $value
}

function Save-GSCodeAppSettingsJson([string]$Path, $Value) {
  Assert-GSCodeAppSettingsPath $Path
  Set-GSCodeSetupAtomicFile $Path ([Text.UTF8Encoding]::new($false).GetBytes(($Value | ConvertTo-Json -Depth 100)))
}

function Set-GSCodeAppJsonValue($Object, [string[]]$Keys, $Value) {
  Set-GSCodeSetupJsonSlot $Object $Keys @{ exists=$true; value=$Value }
}

function Assert-GSCodeAppSettingsUnchanged([string]$Path, [string]$Digest) {
  if ((Get-GSCodeSetupDigest $Path) -cne $Digest) { throw 'GSSETUP: 설정 준비 중 AI 설정이 변경되었습니다. 현재 설정을 보존했습니다. 앱을 닫고 다시 시도해 주세요.' }
}

function Set-GSCodeCodexAppSettings([string]$Root, [string]$McpUrl) {
  $homeDirectory = if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $env:USERPROFILE '.codex' }
  $path = Join-Path $homeDirectory 'config.toml'
  Assert-GSCodeAppSettingsPath $path
  $originalDigest = Get-GSCodeSetupDigest $path
  $text = if (Test-Path -LiteralPath $path) { [IO.File]::ReadAllText($path) } else { '' }
  $null = Get-GSCodeSetupCodexMcp $text
  $market = Join-Path $Root 'plugins'
  $existing = Get-GSCodeSetupOwnedText $text 'toml' 'marketplaces.gscode-start'
  if ($existing.value) {
    $source = [regex]::Match($existing.value, '(?m)^[ \t]*source[ \t]*=[ \t]*(["''])(.*?)\1[ \t]*(?:#[^\r\n]*)?\r?$')
    if (-not $source.Success) { throw 'GSSETUP: 기존 GSCode 마켓 설정 형식을 확인해 주세요. 설정은 유지했습니다.' }
    $previous = $source.Groups[2].Value
    if ($source.Groups[1].Value -eq '"') { try { $previous = ConvertFrom-Json ('"' + $previous + '"') } catch { throw 'GSSETUP: 기존 GSCode 마켓 경로 형식을 확인해 주세요.' } }
    if ($previous.StartsWith('\\?\')) { $previous = $previous.Substring(4) }
    if ([IO.Path]::GetFullPath($previous).TrimEnd('\','/') -ine [IO.Path]::GetFullPath($market).TrimEnd('\','/')) { throw 'GSSETUP: 다른 위치의 GSCode 마켓이 등록되어 있습니다. 기존 설치 위치를 확인해 주세요.' }
  }
  $blocks = [ordered]@{
    'marketplaces.gscode-start' = ('source_type = "local"' + "`nsource = " + (($market.Replace('\','/')) | ConvertTo-Json -Compress))
    'plugins."gscode@gscode-start"' = "enabled = true`n`n[plugins.`"gscode@gscode-start`".mcp_servers.gscode]`nenabled = false"
    'plugins."gscode@gscode"' = 'enabled = false'
    'mcp_servers.gscode-start' = ('url = ' + ($McpUrl | ConvertTo-Json -Compress))
  }
  foreach ($key in $blocks.Keys) {
    if ($key -ceq 'mcp_servers.gscode-start') {
      $server = Get-GSCodeSetupCodexMcp $text
      if ($server) {
        $text = Set-GSCodeSetupCodexMcpUrl $text $McpUrl
        $server = Get-GSCodeSetupCodexMcp $text
        $text = $text.Remove($server.block.Index, $server.block.Length)
        # 기존 관리 테이블 순서를 유지해 첫 설치와 재설치의 결과를 같게 한다.
        $newline = if ($server.block.Value.Contains("`r`n")) { "`r`n" } else { "`n" }
        $text = $text.TrimEnd() + "`n`n" + $server.block.Value.TrimEnd("`r", "`n") + $newline
        continue
      }
    }
    $owned = Get-GSCodeSetupOwnedText $text 'toml' $key
    $text = Remove-GSCodeSetupOwnedText $text $owned
    $text = $text.TrimEnd() + "`n`n[" + $key + "]`n" + $blocks[$key] + "`n"
  }
  Assert-GSCodeAppSettingsUnchanged $path $originalDigest
  Set-GSCodeSetupAtomicFile $path ([Text.UTF8Encoding]::new($false).GetBytes($text.TrimStart("`r","`n")))
}

function Set-GSCodeClaudeAppSettings([string]$Root, [string]$McpUrl) {
  $homeDirectory = if ($env:CLAUDE_CONFIG_DIR) { $env:CLAUDE_CONFIG_DIR } else { Join-Path $env:USERPROFILE '.claude' }
  $mcpPath = if ($env:CLAUDE_CONFIG_DIR) { Join-Path $homeDirectory '.claude.json' } else { Join-Path $env:USERPROFILE '.claude.json' }
  $settingsPath = Join-Path $homeDirectory 'settings.json'
  $mcpDigest = Get-GSCodeSetupDigest $mcpPath
  $settingsDigest = Get-GSCodeSetupDigest $settingsPath
  # 양쪽 파일을 먼저 읽고 검사한다. 실패하면 원래 파일을 먼저 지우지 않는다.
  $mcp = Read-GSCodeAppSettingsJson $mcpPath
  $settings = Read-GSCodeAppSettingsJson $settingsPath
  $market = Join-Path $Root 'claude/plugins'
  $existing = Get-GSCodeSetupJsonSlot $settings @('extraKnownMarketplaces','gscode-start-claude','source','path')
  if ($existing.exists -and [IO.Path]::GetFullPath([string]$existing.value).TrimEnd('\','/') -ine [IO.Path]::GetFullPath($market).TrimEnd('\','/')) { throw 'GSSETUP: 다른 위치의 Claude GSCode 마켓이 등록되어 있습니다. 기존 설치 위치를 확인해 주세요.' }
  Set-GSCodeAppJsonValue $mcp @('mcpServers','gscode-start-claude') ([pscustomobject]@{ type='http'; url=$McpUrl })
  Set-GSCodeAppJsonValue $settings @('extraKnownMarketplaces','gscode-start-claude') ([pscustomobject]@{ source=[pscustomobject]@{ source='directory'; path=$market } })
  Set-GSCodeAppJsonValue $settings @('enabledPlugins','gscode@gscode-start-claude') $true
  Set-GSCodeAppJsonValue $settings @('pluginConfigs','gscode@gscode-start-claude','options','server_url') $McpUrl
  Assert-GSCodeAppSettingsUnchanged $mcpPath $mcpDigest
  Assert-GSCodeAppSettingsUnchanged $settingsPath $settingsDigest
  Save-GSCodeAppSettingsJson $mcpPath $mcp
  Assert-GSCodeAppSettingsUnchanged $settingsPath $settingsDigest
  Save-GSCodeAppSettingsJson $settingsPath $settings
}

Export-ModuleMember -Function Set-GSCodeCodexAppSettings, Set-GSCodeClaudeAppSettings
