param([Parameter(Mandatory)][string]$PayloadPath, [switch]$RealClients, [string[]]$ClientCases = @('codex','claude','codex,claude'))
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.SetupConnection.psm1') -Force
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-switch-' + [Guid]::NewGuid().ToString('N'))
$previous = @{}
foreach ($key in @('CODEX_HOME','CLAUDE_CONFIG_DIR','CLAUDE_CODE_PLUGIN_CACHE_DIR')) { $previous[$key] = [Environment]::GetEnvironmentVariable($key) }
function Check($Value, [string]$Message) { if (-not $Value) { throw $Message } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action } catch { $failed = $true }; Check $failed 'Expected rejection' }
function Configure([string]$Root, [string]$Client, [string]$Transaction) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = Join-Path $PSHOME 'powershell.exe'
  $start.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $Root 'windows/Setup-Support.ps1') + '" -Action Configure -InstallRoot "' + $Root + '" -Client ' + $Client + ' -Transaction "' + $Transaction + '"'
  $start.UseShellExecute = $false; $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
  foreach ($key in @('OPENAI_API_KEY','ANTHROPIC_API_KEY','CLAUDE_CODE_OAUTH_TOKEN','CODEX_CA_CERTIFICATE','SSL_CERT_FILE','NODE_EXTRA_CA_CERTS')) { $start.EnvironmentVariables[$key] = '' }
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync(); $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(180000)) { $process.Kill(); throw 'Fixture configure timeout' }
    Check ($process.ExitCode -eq 0) ('Fixture Configure failed: ' + $Client + '; ' + $output.Result)
  } finally { $process.Dispose() }
}
try {
  foreach ($clients in $ClientCases) {
    $scope = Join-Path $fixture $clients.Replace(',', '-')
    $root = Join-Path $scope 'GSCode'; $env:CODEX_HOME = Join-Path $scope 'codex'; $env:CLAUDE_CONFIG_DIR = Join-Path $scope 'claude'
    $env:CLAUDE_CODE_PLUGIN_CACHE_DIR = Join-Path $env:CLAUDE_CONFIG_DIR 'plugins'
    $null = New-Item -ItemType Directory -Force $scope, $env:CODEX_HOME, $env:CLAUDE_CONFIG_DIR
    Copy-Item -LiteralPath $PayloadPath -Destination $root -Recurse
    $configPath = Join-Path $root 'bundle.json'
    $config = Get-Content -Raw -Encoding UTF8 $configPath | ConvertFrom-Json
    $config.mcpUrl = 'https://new.example.org/mcp'
    [IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 30))
    $codexPath = Join-Path $env:CODEX_HOME 'config.toml'
    $claudePath = Join-Path $env:CLAUDE_CONFIG_DIR '.claude.json'
    [IO.File]::WriteAllText($codexPath, "# fixture preserve`nmodel_reasoning_effort = `"low`"`n[mcp_servers.other]`nurl = `"https://other.example.org/mcp`"`n")
    [IO.File]::WriteAllText($claudePath, '{"mcpServers":{"other":{"type":"http","url":"https://other.example.org/mcp"}},"fixture":"preserve"}')
    [IO.File]::WriteAllText((Join-Path $env:CODEX_HOME 'auth.json'), '{"fixture":"login-preserve"}')
    [IO.File]::WriteAllText((Join-Path $env:CLAUDE_CONFIG_DIR '.credentials.json'), '{"fixture":"login-preserve"}')
    [IO.File]::WriteAllText((Join-Path $root 'PLAN.md'), 'plan-preserve')
    $projects = Join-Path $root 'projects'; $null = New-Item -ItemType Directory $projects
    [IO.File]::WriteAllText((Join-Path $projects 'keep.txt'), 'project-preserve')
    Check ((Get-GSCodeSetupConnection $root $root $clients).changes.Count -eq 0) 'Fresh install requested transition'
    if ($RealClients) {
      $transaction = Join-Path $scope 'fresh'
      Start-GSCodeSetupConnection $root $root $clients $transaction
      foreach ($client in $clients.Split(',')) { Configure $root $client $transaction }
      # 같은 서버 재설치와 삭제된 동일 GSCode 마켓 경로 복구: NSIS가 파일을 먼저 복원한다.
      $market = Join-Path $root 'plugins'
      Check ([IO.Path]::GetFullPath($market).StartsWith([IO.Path]::GetFullPath($fixture))) 'Unsafe fixture path'
      Move-Item -LiteralPath $market -Destination (Join-Path $root 'plugins.removed')
      Copy-Item -LiteralPath (Join-Path $PayloadPath 'plugins') -Destination $market -Recurse
      $transaction = Join-Path $scope 'reinstall'
      Start-GSCodeSetupConnection $root $root $clients $transaction
      foreach ($client in $clients.Split(',')) { Configure $root $client $transaction }
      Check ((Get-GSCodeSetupConnection $root $root $clients).changes.Count -eq 0) 'Same-server reinstall failed'
    }
    # 제거 후 남은 MCP와 로컬→운영 전환을 같은 fixture로 재현한다.
    if ($clients.Split(',') -contains 'codex') {
      $text = [IO.File]::ReadAllText($codexPath)
      $block = Get-GSCodeSetupTomlBlock $text 'mcp_servers.gscode-start'
      if ($block) { $text = $text.Remove($block.Index, $block.Length) }
      [IO.File]::WriteAllText($codexPath, ($text + "`n[mcp_servers.gscode-start]`nurl = `"http://localhost:8080/mcp`"`n"))
    }
    if ($clients.Split(',') -contains 'claude') {
      $json = Get-Content -Raw -Encoding UTF8 $claudePath | ConvertFrom-Json
      $json.mcpServers | Add-Member -NotePropertyName 'gscode-start-claude' -NotePropertyValue @{type='http';url='http://localhost:8080/mcp'} -Force
      [IO.File]::WriteAllText($claudePath, ($json | ConvertTo-Json -Depth 30))
      if ($RealClients) {
        $settingsPath = Join-Path $env:CLAUDE_CONFIG_DIR 'settings.json'
        $settings = Get-Content -Raw -Encoding UTF8 $settingsPath | ConvertFrom-Json
        $settings.pluginConfigs.'gscode@gscode-start-claude'.options.server_url = 'http://localhost:8080/mcp'
        [IO.File]::WriteAllText($settingsPath, ($settings | ConvertTo-Json -Depth 100))
      }
    }
    $plan = Get-GSCodeSetupConnection $root $root $clients
    Check ($plan.changes.Count -ge $clients.Split(',').Count) 'Missing transition distinction'
    $beforeCodex = [IO.File]::ReadAllText($codexPath); $beforeClaude = [IO.File]::ReadAllText($claudePath)
    $transaction = Join-Path $scope 'switch'
    Reject { Start-GSCodeSetupConnection $root $root $clients $transaction }
    Check (-not (Test-Path $transaction)) 'Cancel changed state'
    Check ([IO.File]::ReadAllText($codexPath) -ceq $beforeCodex) 'Cancel changed Codex settings'
    Check ([IO.File]::ReadAllText($claudePath) -ceq $beforeClaude) 'Cancel changed Claude settings'
    Start-GSCodeSetupConnection $root $root $clients $transaction -AllowConnectionChange
    foreach ($client in $clients.Split(',')) {
      if ($RealClients) { Configure $root $client $transaction } else { Set-GSCodeSetupConnection $root $client $transaction }
    }
    if ($RealClients) { Check ((Get-GSCodeSetupConnection $root $root $clients).changes.Count -eq 0) 'Transition did not apply' }
    if ($RealClients -and $clients.Split(',') -contains 'claude') {
      $settings = Get-Content -Raw -Encoding UTF8 (Join-Path $env:CLAUDE_CONFIG_DIR 'settings.json') | ConvertFrom-Json
      Check ($settings.pluginConfigs.'gscode@gscode-start-claude'.options.server_url -ceq $config.mcpUrl) 'Claude plugin server did not transition with MCP'
    }
    $codexAfter = [IO.File]::ReadAllText($codexPath)
    Check ($codexAfter.Contains('# fixture preserve') -and $codexAfter.Contains('[mcp_servers.other]')) 'Transition lost unrelated Codex settings'
    $claudeAfter = Get-Content -Raw -Encoding UTF8 $claudePath | ConvertFrom-Json
    Check ($claudeAfter.fixture -ceq 'preserve' -and $claudeAfter.mcpServers.other.url -ceq 'https://other.example.org/mcp') 'Transition lost unrelated Claude settings'
    if ($clients -eq 'codex') { Check ([IO.File]::ReadAllText($claudePath) -ceq $beforeClaude) 'Unselected Claude changed' }
    if ($clients -eq 'claude') { Check ($codexAfter -ceq $beforeCodex) 'Unselected Codex changed' }
    # 마지막 AI 설정 후 Record/레지스트리 실패 상황: 두 AI를 모두 원상 복구한다.
    Restore-GSCodeSetupConnection $transaction
    Check ([IO.File]::ReadAllText($codexPath) -ceq $beforeCodex) 'Codex rollback lost settings'
    Check ([IO.File]::ReadAllText($claudePath) -ceq $beforeClaude) 'Claude rollback lost settings'
    Check ([IO.File]::ReadAllText((Join-Path $env:CODEX_HOME 'auth.json')) -ceq '{"fixture":"login-preserve"}') 'Codex login changed'
    Check ([IO.File]::ReadAllText((Join-Path $env:CLAUDE_CONFIG_DIR '.credentials.json')) -ceq '{"fixture":"login-preserve"}') 'Claude login changed'
    Check ([IO.File]::ReadAllText((Join-Path $root 'PLAN.md')) -ceq 'plan-preserve') 'PLAN lost'
    Check ([IO.File]::ReadAllText((Join-Path $projects 'keep.txt')) -ceq 'project-preserve') 'Project lost'
    $planPath = Join-Path $scope 'plan.ini'
    Write-GSCodeSetupConnection $root $root $clients $planPath
    if ($clients -eq 'claude') { [IO.File]::AppendAllText($claudePath, ' ') } else { [IO.File]::AppendAllText($codexPath, "`n# concurrent edit`n") }
    Reject { Start-GSCodeSetupConnection $root $root $clients (Join-Path $scope 'stale-plan') -AllowConnectionChange -PlanPath $planPath }
    if ($clients.Split(',') -contains 'codex') {
      [IO.File]::AppendAllText($codexPath, "headers = { Authorization = `"fixture-secret`" }`n")
      Reject { Get-GSCodeSetupConnection $root $root $clients }
    }
    Write-Host ('PASS fresh, consent/cancel, residual settings, rollback, preservation: ' + $clients)
  }
  Write-Host ('Fixture: ' + $fixture)
} finally {
  foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key]) }
}
