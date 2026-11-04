param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-claude-test-' + [Guid]::NewGuid().ToString('N'))
Expand-Archive -LiteralPath $BundlePath -DestinationPath $fixture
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

foreach ($status in @('Connected', '✓ Connected', '√ Connected', 'Not Connected', 'Failed to connect', 'Needs authentication', 'Pending approval')) {
  Check ('Claude 상태를 정확히 판정: ' + $status) {
    $module = Import-Module $modulePath -Force -PassThru
    $state = & $module {
      param($Status)
      $script:status = $Status
      function script:Invoke-GSCodeClaudeCli { return [pscustomobject]@{ exitCode = 0; output = ('Status: ' + $script:status) } }
      Get-GSCodeClaudeMcpState 'claude.exe'
    } $status
    $expected = if ($status -in @('Connected', '✓ Connected', '√ Connected')) { 'ready' } elseif ($status -eq 'Needs authentication') { 'reauth' } else { 'unavailable' }
    Equal $state $expected
  }
}
foreach ($success in @($true, $false)) {
  Check ('Claude OAuth는 한 번만 요청하고 재검사: ' + $success) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Success, $Path)
      $script:success = $Success; $script:logins = 0; $script:checks = 0
      function script:Get-GSCodeClaudeMcpState { $script:checks++; if ($script:checks -eq 1) { return 'reauth' }; return 'ready' }
      function script:Invoke-GSCodeClaudeLogin {
        param($ClaudePath)
        $script:logins++
        if (-not $script:success) { throw 'cancelled' }
      }
      $failed = $false; try { Confirm-GSCodeClaudeConnection 'claude.exe' $Path } catch { $failed = $true }
      return [pscustomobject]@{ failed = $failed; logins = $script:logins; checks = $script:checks }
    } $success (Join-Path $fixture 'status.json')
    Equal $result.failed (-not $success); Equal $result.logins 1
    Equal $result.checks $(if ($success) { 2 } else { 1 })
  }
}

foreach ($mode in @('success', 'cancel', 'timeout')) {
  Check ('Claude 로그인은 보이는 공식 CLI로 실행하고 취소·만료 시 중단: ' + $mode) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Mode)
      $script:mode=$Mode; $script:killed=$false; $script:disposed=$false; $script:launch=$null
      function script:Start-Process {
        param($FilePath, $ArgumentList, $WindowStyle, [switch]$PassThru, $ErrorAction)
        $script:launch=[pscustomobject]@{ path=$FilePath; args=($ArgumentList -join ' '); style=$WindowStyle; passThru=$PassThru.IsPresent }
        $p=[pscustomobject]@{Handle=1; ExitCode=$(if($script:mode -eq 'cancel'){1}else{0})}
        $p | Add-Member ScriptMethod WaitForExit { param($Timeout); return $script:mode -ne 'timeout' }
        $p | Add-Member ScriptMethod Kill { $script:killed=$true }
        $p | Add-Member ScriptMethod Dispose { $script:disposed=$true }
        return $p
      }
      $failed=$false; try { Invoke-GSCodeClaudeLogin 'C:\fixture path\claude.exe' 123 } catch { $failed=$true }
      return [pscustomobject]@{failed=$failed;launch=$script:launch;killed=$script:killed;disposed=$script:disposed}
    } $mode
    Equal $result.failed ($mode -ne 'success')
    Equal $result.launch.style 'Normal'
    Equal $result.launch.path 'C:\fixture path\claude.exe'
    Equal $result.launch.args 'mcp login gscode-start-claude'
    Equal $result.launch.passThru $true
    Equal $result.killed ($mode -eq 'timeout')
    Equal $result.disposed $true
  }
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

Check 'CLI 프로세스 인자의 따옴표·역슬래시·한글 보존' {
  Import-Module $modulePath -Force
  $executable = Join-Path $fixture 'echo.exe'
  Add-Type -OutputAssembly $executable -OutputType ConsoleApplication -TypeDefinition 'using System; using System.Text; public class GSCodeArgEcho { public static void Main(string[] args) { Console.OutputEncoding = Encoding.UTF8; foreach(var a in args) Console.WriteLine(Convert.ToBase64String(Encoding.UTF8.GetBytes(a))); } }'
  $values = @('한글 & $()', 'quote"inside', 'C:\space name\')
  $result = Invoke-GSCodeClaudeCli $executable $values
  Equal $result.exitCode 0
  $actual = @($result.output.Trim() -split "`r?`n" | ForEach-Object { [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($_)) })
  Equal $actual.Count $values.Count
  for ($i = 0; $i -lt $values.Count; $i++) { Equal $actual[$i] $values[$i] }
}

foreach ($scenario in @('fresh', 'existing', 'wrong-url', 'wrong-market')) {
  Check ('Claude 전용 플러그인·MCP 준비와 충돌 보존: ' + $scenario) {
    $module = Import-Module $modulePath -Force -PassThru
    $result = & $module {
      param($Root, $Scenario)
      $script:scenario = $Scenario; $script:root = $Root; $script:calls = @()
      function script:Get-GSCodeClaude { return 'claude.exe' }
      function script:Invoke-GSCodeClaudeCli {
        param($ClaudePath, $Arguments, $TimeoutMilliseconds)
        $text = $Arguments -join ' '; $script:calls += $text
        $output = ''; $code = 0
        switch -Regex ($text) {
          '^plugin marketplace list --json$' {
            $output = if ($script:scenario -eq 'fresh') { '[]' } else {
              $path = if ($script:scenario -eq 'wrong-market') { Join-Path $script:root 'other-market' } else { Join-Path $script:root 'claude/plugins' }
              ConvertTo-Json -InputObject @(@{ name = 'gscode-start-claude'; installLocation = $path }) -Compress
            }
          }
          '^mcp get ' {
            if ($script:scenario -eq 'fresh') { $code = 1 } else {
              $url = (Get-GSCodeConfig $script:root).mcpUrl
              if ($script:scenario -eq 'wrong-url') { $url += '/other' }
              $output = 'URL: ' + $url + "`nStatus: Connected"
            }
          }
        }
        return [pscustomobject]@{ exitCode = $code; output = $output }
      }
      $failed = $false; try { $null = Initialize-GSCodeClaude $Root } catch { $failed = $true }
      return [pscustomobject]@{ failed = $failed; calls = $script:calls }
    } $fixture $scenario
    Equal $result.failed ($scenario -like 'wrong-*')
    Equal (($result.calls -join ';') -match 'codex') $false
    if ($scenario -eq 'fresh') { Equal (($result.calls -join ';') -match 'mcp add --transport http --scope user gscode-start-claude') $true }
    if ($scenario -eq 'existing') { Equal (($result.calls -join ';') -match 'mcp add') $false }
    $copy = Get-Content -Raw -Encoding UTF8 (Join-Path $fixture 'claude/plugins/gscode/.mcp.json') | ConvertFrom-Json
    Equal @($copy.mcpServers.PSObject.Properties).Count 0
    $source = Get-Content -Raw -Encoding UTF8 (Join-Path $fixture 'plugins/gscode/.mcp.json') | ConvertFrom-Json
    Equal ($null -ne $source.mcpServers.PSObject.Properties['gscode']) $true
    $null = Assert-GSCodeBundle $fixture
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
  $env:GSCODE_TEST_CLAUDE_LINK = $record
  try {
    # OS 앱 실행·OAuth만 대체하고 실제 URI 진입점과 자식 프로세스는 실행한다.
    [IO.File]::AppendAllText($modulePath, @'

function Set-GSCodeClaudeLocalCa { }
function Get-GSCodeClaude { return 'fixture-claude.exe' }
function Confirm-GSCodeClaudeConnection { }
function Open-GSCodeClaudeDesktop([string]$Workspace, [string]$Prompt, [string]$Root) {
  [IO.File]::WriteAllText($env:GSCODE_TEST_CLAUDE_LINK, (Get-GSCodeClaudeDesktopUri $Workspace $Prompt $Root))
}
Export-ModuleMember -Function *-GSCode*
'@, [Text.UTF8Encoding]::new($true))
    $prerequisitePath = Join-Path $fixture 'windows/GSCode.Prerequisites.psm1'
    [IO.File]::AppendAllText($prerequisitePath, "`nfunction Test-GSCodeClaudeDesktopInstalled { return `$true }; Export-ModuleMember -Function *-GSCode*", [Text.UTF8Encoding]::new($true))
    $config = Get-GSCodeConfig $fixture
    foreach ($relative in @('windows/GSCode.Claude.psm1', 'windows/GSCode.Prerequisites.psm1')) {
      $config.files.PSObject.Properties[$relative].Value = (Get-FileHash -LiteralPath (Join-Path $fixture $relative) -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    Write-GSCodeJson (Join-Path $fixture 'bundle.json') $config
    Write-GSCodeJson (Join-Path $fixture 'ready-claude.json') @{ version = $config.version; client = 'claude' }
    $sessions = Assert-GSCodeDirectory (Join-Path $fixture 'sessions')
    $current = Get-Process -Id $PID
    Write-GSCodeJson (Join-Path $sessions 'shared.process.json') @{ processId = $PID; startedAt = $current.StartTime.ToUniversalTime().Ticks.ToString() }
    $session = [pscustomobject]@{ client = 'claude'; workspace = $fixture; prompt = 'Claude 준비 확인' }
    Equal (Start-GSCodeSession $fixture $session 'shared') $true
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $statusPath = Join-Path $sessions 'shared-claude.status.json'
    do {
      Start-Sleep -Milliseconds 150
      $state = if (Test-Path -LiteralPath $statusPath) { (Get-Content -Raw -Encoding UTF8 $statusPath | ConvertFrom-Json).state } else { '' }
    } while ($state -notin @('requested', 'failed') -and $timer.Elapsed.TotalSeconds -lt 15)
    Equal $state 'requested'
    Equal ([Uri][IO.File]::ReadAllText($record)).Scheme 'claude'
    Equal (Test-Path -LiteralPath (Join-Path $sessions 'shared.process.json')) $true
  } finally { $env:GSCODE_TEST_CLAUDE_LINK = $savedRecord }
}
Write-Host ($passed.ToString() + ' Claude scenarios passed; fixtures: ' + $fixture)
