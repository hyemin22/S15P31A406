param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-claude-test-' + [Guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $BundlePath) { Expand-Archive -LiteralPath $BundlePath -DestinationPath $fixture }
else {
  $payload=(Get-Content -LiteralPath (Join-Path $PSScriptRoot '../build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json).payload
  Copy-Item -LiteralPath $payload -Destination $fixture -Recurse
}
Import-Module (Join-Path $fixture 'windows/GSCode.Launcher.psm1') -Force
$modulePath = Join-Path $fixture 'windows/GSCode.Claude.psm1'
$passed = 0
function Equal($Actual, $Expected) { if ($Actual -ne $Expected) { throw "Expected <$Expected>, got <$Actual>" } }
function Check([string]$Name, [scriptblock]$Body) { & $Body; $script:passed++; Write-Host ('PASS ' + $Name) }
function Reject([scriptblock]$Body) { $rejected = $false; try { & $Body | Out-Null } catch { $rejected = $true }; Equal $rejected $true }

Check 'Claude URI와 기존 Codex URI를 분리하고 외부 도구 값은 거절' {
  $id = [Guid]::NewGuid().ToString()
  $legacy = Read-GSCodeRequest ('gscode://plan?requestId=' + $id + '&idea=test&saveOnly=true')
  Equal (Get-GSCodeClient $legacy) 'codex'
  Equal ($null -eq $legacy.PSObject.Properties['client']) $true
  $claude = Read-GSCodeRequest ('gscode://plan?requestId=' + $id + '&idea=test&saveOnly=true&client=claude')
  $a = Get-GSCodeSession $fixture $legacy
  $b = Get-GSCodeSession $fixture $claude
  Equal ($a.workspace -ne $b.workspace) $true
  Equal $b.client 'claude'
  Equal ($b.prompt -match '-Client claude') $true
  Reject { Read-GSCodeRequest 'gscode://project?projectId=1&client=other' }
  Reject { Start-GSCodeSession $fixture $b '' }
}

Check 'Claude 기획·재실행·기존 UUID 폴더의 이름과 PLAN 보존' {
  $idea='월별 매출 대시보드'
  $request=Read-GSCodeRequest ('gscode://plan?requestId='+[Guid]::NewGuid().ToString('D')+'&idea='+[Uri]::EscapeDataString($idea)+'&client=claude')
  $session=Get-GSCodeSession $fixture $request
  Equal ([IO.Path]::GetFileName($session.workspace)) $idea
  Equal ([IO.Path]::GetDirectoryName([IO.Path]::GetDirectoryName($session.workspace))) (Join-Path $fixture 'workspaces/claude')
  [IO.File]::WriteAllText((Join-Path $session.workspace 'PLAN.md'),'claude plan')
  Equal (Get-GSCodeSession $fixture $request).workspace $session.workspace
  Equal ([IO.File]::ReadAllText((Join-Path $session.workspace 'PLAN.md'))) 'claude plan'
  Import-Module $modulePath -Force
  $uri=[Uri](Get-GSCodeClaudeDesktopUri $session.workspace $session.prompt $fixture)
  $folder=($uri.Query.TrimStart('?').Split('&') | Where-Object { $_.StartsWith('folder=') }) -split '=',2
  Equal ([Uri]::UnescapeDataString($folder[1])) $session.workspace
  $legacyRequest=Read-GSCodeRequest ('gscode://plan?requestId='+[Guid]::NewGuid().ToString('D')+'&idea=legacy&client=claude')
  $legacy=Assert-GSCodeDirectory (Join-Path $fixture ('workspaces/claude/'+$legacyRequest.requestId))
  Write-GSCodeJson (Join-Path $legacy 'GSCode.request.json') $legacyRequest
  [IO.File]::WriteAllText((Join-Path $legacy 'PLAN.md'),'legacy claude plan')
  Equal (Get-GSCodeSession $fixture $legacyRequest).workspace $legacy
  Equal ([IO.File]::ReadAllText((Join-Path $legacy 'PLAN.md'))) 'legacy claude plan'
}

Check '공식 Claude 링크에 폴더·한글·특수문자를 데이터로 전달' {
  Import-Module $modulePath -Force
  $workspace = Assert-GSCodeDirectory (Join-Path $fixture 'workspaces/한글 공백')
  $prompt = '기획 & + "특수" $()'
  $uri = [Uri](Get-GSCodeClaudeDesktopUri $workspace $prompt $fixture)
  Equal $uri.Scheme 'claude'; Equal $uri.Host 'code'; Equal $uri.AbsolutePath '/new'
  $values = @{}
  foreach ($pair in $uri.Query.TrimStart('?').Split('&')) { $parts = $pair.Split('='); $values[$parts[0]] = [Uri]::UnescapeDataString($parts[1]) }
  Equal $values.folder $workspace
  Equal ($values.q.StartsWith($prompt)) $true
  Equal ($values.q -match '"client":"claude"') $true
  Reject { Get-GSCodeClaudeDesktopUri 'relative' $prompt $fixture }
}

# 독립 CLI의 로그인·설치 검사는 desktop_apps_test와 desktop_settings_test의 앱 기반 경로로 대체한다.

Check 'Claude 앱 준비에서 플랫폼 연결만 분리하고 복수 선택 MCP 보존' {
  $previousClaudeHome = $env:CLAUDE_CONFIG_DIR
  $previousClaudeCache = $env:CLAUDE_CODE_PLUGIN_CACHE_DIR
  try {
    $env:CLAUDE_CONFIG_DIR = Join-Path $fixture 'isolated-claude'
    $env:CLAUDE_CODE_PLUGIN_CACHE_DIR = Join-Path $fixture 'isolated-claude-cache'
    $module = Import-Module $modulePath -Force -PassThru
    & $module {
      param($Root)
      function script:Test-GSCodeDesktopApp { return $true }
      Initialize-GSCodeClaude $Root
    } $fixture
    $copy = Get-Content -Raw -Encoding UTF8 (Join-Path $fixture 'claude/plugins/gscode/.mcp.json') | ConvertFrom-Json
    Equal @($copy.mcpServers.PSObject.Properties).Count 1
    Equal $copy.mcpServers.'gscode-choice'.type 'stdio'
    Equal ($null -eq $copy.mcpServers.PSObject.Properties['gscode']) $true
    $source = Get-Content -Raw -Encoding UTF8 (Join-Path $fixture 'plugins/gscode/.mcp.json') | ConvertFrom-Json
    Equal ($null -ne $source.mcpServers.PSObject.Properties['gscode']) $true
    $null = Assert-GSCodeBundle $fixture
  } finally {
    $env:CLAUDE_CONFIG_DIR = $previousClaudeHome
    $env:CLAUDE_CODE_PLUGIN_CACHE_DIR = $previousClaudeCache
  }
}


Check 'Claude 로컬 설정·기존 환경·Codex 환경은 보존' {
  Import-Module $modulePath -Force
  $savedNode = $env:NODE_EXTRA_CA_CERTS; $savedCodex = $env:CODEX_CA_CERTIFICATE
  try {
    $workspace = Assert-GSCodeDirectory (Join-Path $fixture 'settings-workspace')
    $settingsFolder = Assert-GSCodeDirectory (Join-Path $workspace '.claude')
    $settingsPath = Join-Path $settingsFolder 'settings.local.json'
    Write-GSCodeJson $settingsPath @{ permissions = @{ allow = @('Read') }; env = @{ KEEP = 'value' } }
    $env:NODE_EXTRA_CA_CERTS = Join-Path $fixture 'public.pem'
    [IO.File]::WriteAllText($env:NODE_EXTRA_CA_CERTS, '-----BEGIN CERTIFICATE-----fixture-----END CERTIFICATE-----')
    Set-GSCodeClaudeWorkspace $fixture $workspace
    $settings = Get-Content -Raw -Encoding UTF8 $settingsPath | ConvertFrom-Json
    Equal $settings.env.KEEP 'value'; Equal $settings.permissions.allow[0] 'Read'
    Equal $settings.env.NODE_EXTRA_CA_CERTS $env:NODE_EXTRA_CA_CERTS
    Equal $env:CODEX_CA_CERTIFICATE $savedCodex
  } finally { $env:NODE_EXTRA_CA_CERTS = $savedNode; $env:CODEX_CA_CERTIFICATE = $savedCodex }
}
Check 'Claude 작업 실행기가 Codex 잠금과 분리되어 준비·실행 요청까지 완료' {
  $record = Join-Path $fixture 'claude-link.txt'
  $savedRecord = $env:GSCODE_TEST_CLAUDE_LINK
  $savedClaudeHome = $env:CLAUDE_CONFIG_DIR
  $savedClaudeCache = $env:CLAUDE_CODE_PLUGIN_CACHE_DIR
  $savedNode = $env:NODE_EXTRA_CA_CERTS
  $env:GSCODE_TEST_CLAUDE_LINK = $record
  try {
    $env:CLAUDE_CONFIG_DIR = Assert-GSCodeDirectory (Join-Path $fixture 'worker-claude')
    $env:CLAUDE_CODE_PLUGIN_CACHE_DIR = Join-Path $env:CLAUDE_CONFIG_DIR 'plugins'
    $env:NODE_EXTRA_CA_CERTS = ''
    $userConfig = Join-Path $env:CLAUDE_CONFIG_DIR '.claude.json'
    [IO.File]::WriteAllText($userConfig, '{"projects":{"C:/Example/Work":{"keep":"upper"},"c:/Example/Work":{"keep":"lower"}}}')
    # OS 앱 실행·OAuth만 대체하고 실제 URI 진입점과 자식 프로세스는 실행한다.
    [IO.File]::AppendAllText($modulePath, @'

function Set-GSCodeClaudeLocalCa { }
function Test-GSCodeDesktopApp { return $true }
function Open-GSCodeClaudeDesktop([string]$Workspace, [string]$Prompt, [string]$Root) {
  [IO.File]::WriteAllText($env:GSCODE_TEST_CLAUDE_LINK, (Get-GSCodeClaudeDesktopUri $Workspace $Prompt $Root))
}
Export-ModuleMember -Function *-GSCode*
'@, [Text.UTF8Encoding]::new($true))
    $prerequisitePath = Join-Path $fixture 'windows/GSCode.Prerequisites.psm1'
    [IO.File]::AppendAllText($prerequisitePath, "`nfunction Test-GSCodeClaudeDesktopInstalled { return `$true }; function Update-GSCodeToolPath { }; Export-ModuleMember -Function *-GSCode*", [Text.UTF8Encoding]::new($true))
    $config = Get-GSCodeConfig $fixture
    foreach ($relative in @('windows/GSCode.Claude.psm1', 'windows/GSCode.Prerequisites.psm1')) {
      $config.files.PSObject.Properties[$relative].Value = (Get-FileHash -LiteralPath (Join-Path $fixture $relative) -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    Write-GSCodeJson (Join-Path $fixture 'bundle.json') $config
    # 새 버전 준비부터 실제 Run-Claude 진입점까지 대소문자 경로가 있는 사용자 설정으로 확인한다.
    Write-GSCodeJson (Join-Path $fixture 'ready-claude.json') @{ version = '0.0.0'; client = 'claude'; preparation = 'settings' }
    $sessions = Assert-GSCodeDirectory (Join-Path $fixture 'sessions')
    $current = Get-Process -Id $PID
    Write-GSCodeJson (Join-Path $sessions 'shared.process.json') @{ processId = $PID; startedAt = $current.StartTime.ToUniversalTime().Ticks.ToString() }
    $session = [pscustomobject]@{ client = 'claude'; workspace = $fixture; prompt = 'Claude 준비 확인' }
    Equal (Start-GSCodeSession $fixture $session 'shared') $true
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $statusPath = Join-Path $sessions 'shared-claude.status.json'
    do {
      Start-Sleep -Milliseconds 150
      $currentStatus = Get-Content -LiteralPath $statusPath -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
      $state = if ($currentStatus) { ($currentStatus | ConvertFrom-Json).state } else { '' }
    } while ($state -notin @('requested', 'failed') -and $timer.Elapsed.TotalSeconds -lt 15)
    Equal $state 'requested'
    Equal ([Uri][IO.File]::ReadAllText($record)).Scheme 'claude'
    Equal (Test-Path -LiteralPath (Join-Path $sessions 'shared.process.json')) $true
    Add-Type -AssemblyName System.Web.Extensions
    $parser = New-Object System.Web.Script.Serialization.JavaScriptSerializer
    $preserved = $parser.DeserializeObject([IO.File]::ReadAllText($userConfig))
    Equal $preserved['projects'].get_Count() 2
    Equal $preserved['projects']['C:/Example/Work']['keep'] 'upper'
    Equal $preserved['projects']['c:/Example/Work']['keep'] 'lower'
    Equal $preserved['mcpServers']['gscode-start-claude']['url'] $config.mcpUrl
  } finally {
    $env:GSCODE_TEST_CLAUDE_LINK = $savedRecord
    $env:CLAUDE_CONFIG_DIR = $savedClaudeHome
    $env:CLAUDE_CODE_PLUGIN_CACHE_DIR = $savedClaudeCache
    $env:NODE_EXTRA_CA_CERTS = $savedNode
  }
}
Write-Host ($passed.ToString() + ' Claude scenarios passed; fixtures: ' + $fixture)
