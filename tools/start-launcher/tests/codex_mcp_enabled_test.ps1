$ErrorActionPreference = 'Stop'
$windows = Join-Path $PSScriptRoot '../windows'
Import-Module (Join-Path $windows 'GSCode.AppSettings.psm1') -Force
Import-Module (Join-Path $windows 'GSCode.SetupConnection.psm1') -Force
$fixture = Join-Path $env:TEMP ('gscode-codex-enabled-' + [Guid]::NewGuid().ToString('N'))
$previousHome = $env:CODEX_HOME
$utf8 = [Text.UTF8Encoding]::new($true)
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed=$false; try { & $Action } catch { $failed=$true }; Equal $failed $true }
try {
  $source = Join-Path $fixture 'source'
  $root = Join-Path $fixture 'installed'
  $env:CODEX_HOME = Join-Path $fixture 'codex'
  $null = New-Item -ItemType Directory -Path $source, $root, $env:CODEX_HOME
  $url = 'https://portal.example.test/mcp'
  [IO.File]::WriteAllText((Join-Path $source 'bundle.json'), '{"portalUrl":"https://portal.example.test","mcpUrl":"https://portal.example.test/mcp","gitlabUrl":"https://git.example.test"}', $utf8)
  Copy-Item -LiteralPath (Join-Path $source 'bundle.json') -Destination (Join-Path $root 'bundle.json')
  $path = Join-Path $env:CODEX_HOME 'config.toml'
  foreach ($state in @('true','false','absent','quoted-false','true-last')) {
    # 순서·주석·인용 테이블 키와 다른 MCP도 보존한다.
    $enabledValue = if ($state.StartsWith('true')) { 'true' } else { 'false' }
    $enabled = if ($state -eq 'absent') { '' } elseif ($state -eq 'quoted-false') { "  'enabled' = false # preserve app option`r`n" } else { "  enabled = $enabledValue # preserve app option`r`n" }
    $urlLine = if ($state -eq 'quoted-false') { "'url' = 'http://localhost:8080/mcp' # preserve URL comment`r`n" } else { "url = 'http://localhost:8080/mcp' # preserve URL comment`r`n" }
    $content = if ($state -eq 'true-last') { $urlLine + $enabled } else { $enabled + $urlLine }
    $before = "model = 'fixture-model'`r`n[ mcp_servers . 'gscode-start' ] # preserve section`r`n# preserve comment`r`n${content}`r`n[mcp_servers.other]`r`nurl = 'https://other.example.test/mcp'`r`n"
    [IO.File]::WriteAllText($path, $before, $utf8)
    $planPath = Join-Path $fixture ('plan-' + $state + '.ini')
    $transaction = Join-Path $fixture ('backup-' + $state)
    Equal (Get-GSCodeSetupConnection $source $root 'codex').changes.Count 1
    Write-GSCodeSetupConnection $source $root 'codex' $planPath
    Start-GSCodeSetupConnection $source $root 'codex' $transaction -AllowConnectionChange -PlanPath $planPath
    Set-GSCodeSetupConnection $root 'codex' $transaction
    # 설치기의 실제 전환 단계도 MCP 구역을 지우지 않고 URL만 바꾼다.
    if ($enabled) { Equal ([IO.File]::ReadAllText($path).Contains($enabled)) $true }
    Set-GSCodeCodexAppSettings $root $url
    Save-GSCodeSetupCheckpoint $transaction 'codex'
    $after = [IO.File]::ReadAllText($path)
    $parsed = 'import json,sys,tomllib; print(json.dumps(tomllib.load(open(sys.argv[1],"rb"))))' | python - $path | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Prepared TOML is invalid' }
    Equal $parsed.mcp_servers.'gscode-start'.url $url
    if ($state -eq 'absent') { Equal ($null -eq $parsed.mcp_servers.'gscode-start'.PSObject.Properties['enabled']) $true }
    else {
      Equal $parsed.mcp_servers.'gscode-start'.enabled ($enabledValue -eq 'true')
      Equal $after.Contains($enabled) $true
    }
    Equal $parsed.mcp_servers.other.url 'https://other.example.test/mcp'
    Equal $parsed.model 'fixture-model'
    Equal $after.Contains('# preserve section') $true
    Equal $after.Contains('# preserve comment') $true
    Equal $after.Contains('# preserve URL comment') $true
    Equal (Get-GSCodeSetupConnection $source $root 'codex').changes.Count 0
    Set-GSCodeCodexAppSettings $root $url
    Equal ([IO.File]::ReadAllText($path)) $after
    Restore-GSCodeSetupConnection $transaction
    Equal ([IO.File]::ReadAllText($path)) $before
    Write-Host ('PASS Codex enabled=' + $state + ': inspect, preserve, repeat, rollback')
  }
  foreach ($option in @('enabled = "true"','enabled = TRUE',"enabled = true`nenabled = false",'url = "https://duplicate.example.test/mcp"','unknown_option = true','http_headers = {Authorization = "fixture-value"}',"[mcp_servers.gscode-start.http_headers]`nAuthorization='fixture-value'",'command = "fixture-command"')) {
    $before = "[mcp_servers.gscode-start]`nurl = '$url'`n$option`n"
    [IO.File]::WriteAllText($path, $before, $utf8)
    Reject { Get-GSCodeSetupConnection $source $root 'codex' }
    Reject { Set-GSCodeCodexAppSettings $root $url }
    Equal ([IO.File]::ReadAllText($path)) $before
  }
  Write-Host 'PASS invalid enabled types, duplicates, auth headers and commands stay rejected without writes'
  $before = "[mcp_servers.gscode-start]`nurl = 'http://localhost:8080/mcp'`nenabled = true`n"
  [IO.File]::WriteAllText($path, $before, $utf8)
  $transaction = Join-Path $fixture 'concurrent-enabled'
  Start-GSCodeSetupConnection $source $root 'codex' $transaction -AllowConnectionChange
  $concurrent = $before.Replace('enabled = true', 'enabled = false')
  [IO.File]::WriteAllText($path, $concurrent, $utf8)
  Reject { Set-GSCodeSetupConnection $root 'codex' $transaction }
  Equal ([IO.File]::ReadAllText($path)) $concurrent
  Write-Host 'PASS enabled changed after backup is preserved instead of overwritten'
  Write-Host ('Codex enabled fixtures: ' + $fixture)
} finally { $env:CODEX_HOME = $previousHome }
