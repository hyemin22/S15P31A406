Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')
Import-Module (Join-Path $PSScriptRoot 'GSCode.SetupState.psm1')

function Get-GSCodeSetupHomes {
  $codex = if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $env:USERPROFILE '.codex' }
  $claude = if ($env:CLAUDE_CONFIG_DIR) { $env:CLAUDE_CONFIG_DIR } else { Join-Path $env:USERPROFILE '.claude' }
  $claudeConfig = if ($env:CLAUDE_CONFIG_DIR) { Join-Path $claude '.claude.json' } else { Join-Path $env:USERPROFILE '.claude.json' }
  $cache = if ($env:CLAUDE_CODE_PLUGIN_CACHE_DIR) { $env:CLAUDE_CODE_PLUGIN_CACHE_DIR } else { Join-Path $claude 'plugins' }
  return @{ codex = $codex; claude = $claude; claudeConfig = $claudeConfig; cache = $cache }
}

function Get-GSCodeSetupText([string]$Path) {
  Assert-GSCodeSetupConnectionPath $Path
  if (Test-Path -LiteralPath $Path) { return [IO.File]::ReadAllText($Path) }
  return ''
}

function Assert-GSCodeSetupConnectionPath([string]$Path) {
  if (-not [IO.Path]::IsPathRooted($Path)) { throw 'GSSETUP: 설정 경로는 절대 경로여야 합니다.' }
  $cursor = [IO.Path]::GetFullPath($Path)
  while ($cursor) {
    if ((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'GSSETUP: AI 설정이 연결 파일입니다. 일반 설정 경로를 사용해 주세요.' }
    $parent = [IO.Directory]::GetParent($cursor)
    if (-not $parent) { break }
    $cursor = $parent.FullName
  }
  if (Test-Path -LiteralPath $Path -PathType Container) {
    if (@(Get-ChildItem -LiteralPath $Path -Force -Recurse | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count) { throw 'GSSETUP: 플러그인 백업 경로에 연결 파일이 있습니다. 일반 폴더를 사용해 주세요.' }
  }
}

function Get-GSCodeSetupTomlBlock([string]$Text, [string]$Name) {
  # 문자열 속 가짜 제목을 제외하고 공백·주석·인용 키를 같은 테이블로 읽는다.
  $blocks = (Get-GSCodeSetupOwnedText $Text 'toml' $Name -Exact).parts
  if ((Get-GSCodeSetupOwnedText $Text 'toml' $Name).parts.Count -gt $blocks.Count) { throw 'GSSETUP: GSCode 연결에 사용자 지정 하위 설정이 있습니다. 기존 설정을 확인해 주세요.' }
  if ($blocks.Count -gt 1) { throw 'GSSETUP: GSCode 설정이 중복됩니다. AI 설정의 중복 등록을 확인해 주세요.' }
  if ($blocks.Count) { return $blocks[0] }
  return $null
}

function Get-GSCodeSetupSafeUrl([string]$Value) {
  $uri = $null
  if (-not [Uri]::TryCreate($Value, [UriKind]::Absolute, [ref]$uri) -or $uri.Scheme -notin @('http','https') -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $Value -match '[\r\n]') {
    throw 'GSSETUP: 기존 GSCode 주소에 사용자 지정 인증·입력이 있습니다. 담당자와 연결 설정을 확인해 주세요.'
  }
  return $uri.AbsoluteUri.TrimEnd('/')
}

function Get-GSCodeSetupConnection([string]$SourceRoot, [string]$InstallRoot, [string]$Clients) {
  $config = Get-GSCodeConfig $SourceRoot
  $next = Get-GSCodeSetupSafeUrl $config.mcpUrl
  $homes = Get-GSCodeSetupHomes
  $changes = @()
  $oldBundle = Join-Path $InstallRoot 'bundle.json'
  if (Test-Path -LiteralPath $oldBundle) {
    try { $old = Get-GSCodeConfig $InstallRoot } catch { $old = $null }
    if ($old -and (Get-GSCodeSetupSafeUrl $old.mcpUrl) -cne $next) { $changes += '도우미: ' + ([Uri]$old.mcpUrl).GetLeftPart([UriPartial]::Authority) }
  }
  foreach ($client in $Clients.Split(',')) {
    if ($client -eq 'codex') {
      $text = Get-GSCodeSetupText (Join-Path $homes.codex 'config.toml')
      $block = Get-GSCodeSetupTomlBlock $text 'mcp_servers.gscode-start'
      if ($block) {
        $active = @($block.Value -split '\r?\n' | Where-Object { $_.Trim() -and $_ -notmatch '^\s*(#|\[)' })
        if ($active.Count -ne 1 -or $active[0] -notmatch '^[ \t]*url[ \t]*=[ \t]*["'']([^"'']+)["''][ \t]*(?:#.*)?$') { throw 'GSSETUP: Codex GSCode 연결에 사용자 지정 옵션이 있습니다. 기존 설정을 확인해 주세요.' }
        $url = Get-GSCodeSetupSafeUrl $Matches[1]
        if ($url -cne $next) { $changes += 'Codex: ' + ([Uri]$url).GetLeftPart([UriPartial]::Authority) }
      } elseif ($text -match '(?m)^\s*\[.*gscode-start.*\]' -and $text -match 'mcp_servers.*gscode-start') {
        throw 'GSSETUP: Codex GSCode 연결 형식을 확인하지 못했습니다. 사용자 지정 설정을 확인해 주세요.'
      }
    } elseif ($client -eq 'claude') {
      $text = Get-GSCodeSetupText $homes.claudeConfig
      if ($text) {
        $json = ConvertFrom-GSCodeSetupJson $text
        $slot = Get-GSCodeSetupJsonSlot $json @('mcpServers','gscode-start-claude')
        if ($slot.exists) {
          $server = $slot.value
          if ($server -isnot [Collections.IDictionary] -or @($server.get_Keys() | Where-Object { $_ -cnotin @('type','url') }).Count -or -not $server.ContainsKey('url') -or -not $server.ContainsKey('type') -or $server['type'] -ne 'http') { throw 'GSSETUP: Claude GSCode 연결에 사용자 지정 옵션이 있습니다. user 범위 설정을 확인해 주세요.' }
          $url = Get-GSCodeSetupSafeUrl $server['url']
          if ($url -cne $next) { $changes += 'Claude: ' + ([Uri]$url).GetLeftPart([UriPartial]::Authority) }
        }
      }
      $settingsText = Get-GSCodeSetupText (Join-Path $homes.claude 'settings.json')
      if ($settingsText) {
        $settings = ConvertFrom-GSCodeSetupJson $settingsText
        $slot = Get-GSCodeSetupJsonSlot $settings @('pluginConfigs','gscode@gscode-start-claude','options','server_url')
        if ($slot.exists) {
          $url = Get-GSCodeSetupSafeUrl $slot.value
          if ($url -cne $next) { $changes += 'Claude 플러그인: ' + ([Uri]$url).GetLeftPart([UriPartial]::Authority) }
        }
      }
    } else { throw 'GSSETUP: 설치할 AI 도구를 확인해 주세요.' }
  }
  $fingerprint = @()
  $observed = @($oldBundle)
  if ($Clients.Split(',') -contains 'codex') { $observed += Join-Path $homes.codex 'config.toml' }
  if ($Clients.Split(',') -contains 'claude') { $observed += $homes.claudeConfig; $observed += Join-Path $homes.claude 'settings.json' }
  foreach ($path in $observed) {
    $text = Get-GSCodeSetupText $path
    $hash = [Security.Cryptography.SHA256]::Create()
    try { $fingerprint += [Convert]::ToBase64String($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($text))) } finally { $hash.Dispose() }
  }
  return @{ changes = $changes; next = $next; clients = $Clients; root = [IO.Path]::GetFullPath($InstallRoot); fingerprint = $fingerprint -join ':' }
}

function Write-GSCodeSetupConnection([string]$SourceRoot, [string]$InstallRoot, [string]$Clients, [string]$Path, $Plan = $null) {
  if ($null -eq $Plan) { $Plan = Get-GSCodeSetupConnection $SourceRoot $InstallRoot $Clients }
  Write-GSCodeJson ($Path + '.json') $plan
  [IO.File]::WriteAllLines($Path, @('[connection]', ('required=' + [int]($plan.changes.Count -gt 0)), ('previous=' + ($plan.changes -join ' / ')), ('next=' + ([Uri]$plan.next).GetLeftPart([UriPartial]::Authority))), [Text.Encoding]::Unicode)
}

# 단계 추가 시 대상·소유 키를 여기 선언한다. 공유 설정은 키 단위, 전용 파일/캐시는 전체를 관리한다.
function Get-GSCodeSetupResources([string]$Root, [string]$Clients) {
  $homes = Get-GSCodeSetupHomes
  $resources = @()
  if ($Clients.Split(',') -contains 'codex') {
    $resources += @{ id='codex-config'; client='codex'; path=(Join-Path $homes.codex 'config.toml'); kind='toml'; keys=@('mcp_servers.gscode-start','marketplaces.gscode-start','plugins."gscode@gscode-start"','plugins."gscode@gscode"') }
    $resources += @{ id='codex-env'; client='codex'; path=(Join-Path $homes.codex '.env'); kind='dotenv'; keys=@('CODEX_CA_CERTIFICATE') }
    $resources += @{ id='codex-ready'; client='codex'; path=(Join-Path $Root 'ready.json'); kind='file'; keys=@() }
    $resources += @{ id='codex-ca'; client='codex'; path=(Join-Path $Root 'local-ca.pem'); kind='file'; keys=@() }
    $resources += @{ id='codex-cache'; client='codex'; path=(Join-Path $homes.codex 'plugins/cache/gscode-start'); kind='directory'; keys=@() }
  }
  if ($Clients.Split(',') -contains 'claude') {
    $resources += @{ id='claude-config'; client='claude'; path=$homes.claudeConfig; kind='json'; keys=@(,@('mcpServers','gscode-start-claude')) }
    $resources += @{ id='claude-settings'; client='claude'; path=(Join-Path $homes.claude 'settings.json'); kind='json'; keys=@(@('enabledPlugins','gscode@gscode-start-claude'),@('extraKnownMarketplaces','gscode-start-claude'),@('pluginConfigs','gscode@gscode-start-claude')) }
    $resources += @{ id='claude-markets'; client='claude'; path=(Join-Path $homes.cache 'known_marketplaces.json'); kind='json'; keys=@(,@('gscode-start-claude')) }
    $resources += @{ id='claude-installed'; client='claude'; path=(Join-Path $homes.cache 'installed_plugins.json'); kind='json'; keys=@(,@('plugins','gscode@gscode-start-claude')) }
    $resources += @{ id='claude-ready'; client='claude'; path=(Join-Path $Root 'ready-claude.json'); kind='file'; keys=@() }
    $resources += @{ id='claude-ca'; client='claude'; path=(Join-Path $Root 'claude-ca.pem'); kind='file'; keys=@() }
    $resources += @{ id='claude-market-copy'; client='claude'; path=(Join-Path $Root 'claude/plugins'); kind='directory'; keys=@() }
    $resources += @{ id='claude-cache'; client='claude'; path=(Join-Path $homes.cache 'cache/gscode-start-claude'); kind='directory'; keys=@() }
  }
  return $resources
}

function Get-GSCodeSetupSnapshotPaths([string]$Root, [string]$Clients) { return @(Get-GSCodeSetupResources $Root $Clients | ForEach-Object { $_.path }) }

function Start-GSCodeSetupConnection([string]$SourceRoot, [string]$InstallRoot, [string]$Clients, [string]$Transaction, [switch]$AllowConnectionChange, [string]$PlanPath) {
  $plan = Get-GSCodeSetupConnection $SourceRoot $InstallRoot $Clients
  if ($PlanPath) {
    $approved = Get-Content -Raw -Encoding UTF8 -LiteralPath ($PlanPath + '.json') | ConvertFrom-Json
    if ($approved.fingerprint -cne $plan.fingerprint -or $approved.next -cne $plan.next -or $approved.root -ne $plan.root -or $approved.clients -ne $plan.clients -or ($approved.changes -join '|') -cne ($plan.changes -join '|')) { throw 'GSSETUP: 안내 후 연결 설정이 바뀌었습니다. 설치를 다시 시작해 주세요.' }
  }
  if ($plan.changes.Count -and -not $AllowConnectionChange) { throw 'GSSETUP: 연결 변경 동의가 없어 기존 연결을 유지했습니다.' }
  if (Test-Path -LiteralPath $Transaction) { throw 'GSSETUP: 이전 연결 백업이 남아 있습니다. 복구 후 다시 실행해 주세요.' }
  $null = Assert-GSCodeDirectory $Transaction
  $null = Assert-GSCodeDirectory (Join-Path $Transaction 'after')
  $entries = @()
  foreach ($resource in (Get-GSCodeSetupResources $InstallRoot $Clients)) {
    Assert-GSCodeSetupConnectionPath $resource.path
    $resource.saved = [string]$entries.Count
    $resource.exists = Test-Path -LiteralPath $resource.path
    $resource.digest = Get-GSCodeSetupDigest $resource.path
    $resource.afterDigest = $resource.digest
    if ($resource.exists) {
      Copy-Item -LiteralPath $resource.path -Destination (Join-Path $Transaction $resource.saved) -Recurse -Force
      if ($resource.kind -in @('json','toml','dotenv')) { Copy-Item -LiteralPath $resource.path -Destination (Join-Path (Join-Path $Transaction 'after') $resource.saved) -Force }
      if ((Get-GSCodeSetupDigest (Join-Path $Transaction $resource.saved)) -cne $resource.digest) { throw 'GSSETUP: 백업 중 설정이 변경되었습니다. AI 앱을 닫고 다시 시작해 주세요.' }
    }
    $entries += $resource
  }
  Write-GSCodeJson (Join-Path $Transaction 'state.json') @{ formatVersion=2; plan=$plan; entries=$entries }
}

function Get-GSCodeSetupTransaction([string]$Transaction) {
  Assert-GSCodeSetupConnectionPath $Transaction
  $state = Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $Transaction 'state.json') | ConvertFrom-Json
  if (-not $state.PSObject.Properties['formatVersion'] -or $state.formatVersion -ne 2) { throw 'GSSETUP: 지원하지 않는 연결 백업입니다. 해당 설치기 버전으로 복원해 주세요.' }
  $resources = @(Get-GSCodeSetupResources $state.plan.root $state.plan.clients)
  if ($resources.Count -ne $state.entries.Count) { throw 'GSSETUP: 연결 백업 목록을 확인하지 못했습니다.' }
  for ($index=0; $index -lt $resources.Count; $index++) {
    $entry = $state.entries[$index]; $resource=$resources[$index]
    if ($entry.id -ne $resource.id -or $entry.path -ne $resource.path -or $entry.kind -ne $resource.kind -or $entry.saved -cne [string]$index -or (ConvertTo-GSCodeSetupCanonical $entry.keys) -cne (ConvertTo-GSCodeSetupCanonical $resource.keys)) { throw 'GSSETUP: 연결 백업 경로·소유 항목을 확인하지 못했습니다.' }
    Assert-GSCodeSetupConnectionPath $entry.path
    Assert-GSCodeSetupConnectionPath (Join-Path $Transaction $entry.saved)
    Assert-GSCodeSetupConnectionPath (Join-Path (Join-Path $Transaction 'after') $entry.saved)
  }
  return $state
}

function Save-GSCodeSetupCheckpoint([string]$Transaction, [string]$Client) {
  $state = Get-GSCodeSetupTransaction $Transaction
  foreach ($entry in @($state.entries | Where-Object { $_.client -eq $Client })) {
    $entry.afterDigest = Get-GSCodeSetupDigest $entry.path
    if ($entry.kind -in @('json','toml','dotenv')) {
      $destination = Join-Path (Join-Path $Transaction 'after') $entry.saved
      if (Test-Path -LiteralPath $entry.path) { Set-GSCodeSetupAtomicFile $destination ([IO.File]::ReadAllBytes($entry.path)) }
      else { Set-GSCodeSetupAtomicFile $destination @() -Remove }
    }
  }
  Write-GSCodeJson (Join-Path $Transaction 'state.json') $state
}

function Restore-GSCodeSetupConnection([string]$Transaction) {
  $state = Get-GSCodeSetupTransaction $Transaction
  # 전체 백업과 체크포인트를 검증하고 복원 내용을 준비한 뒤에만 현재 설정을 변경한다.
  $operations = @()
  foreach ($entry in $state.entries) {
    $saved = Join-Path $Transaction $entry.saved
    if ((Get-GSCodeSetupDigest $saved) -cne $entry.digest) { throw 'GSSETUP: 백업이 누락되었거나 손상되었습니다. 현재 설정은 유지했습니다. 백업을 확인해 주세요.' }
    $currentDigest = Get-GSCodeSetupDigest $entry.path
    if ($entry.kind -in @('json','toml','dotenv')) {
      $after = Join-Path (Join-Path $Transaction 'after') $entry.saved
      if ((Get-GSCodeSetupDigest $after) -cne $entry.afterDigest) { throw 'GSSETUP: 설치 후 설정 기록이 손상되었습니다. 현재 설정과 백업을 확인해 주세요.' }
      $beforeText = Get-GSCodeSetupText $saved
      $text = Get-GSCodeSetupRollbackContent $entry $beforeText (Get-GSCodeSetupText $after) (Get-GSCodeSetupText $entry.path)
      $bytes = if ($text -ceq $beforeText -and $entry.exists) { [IO.File]::ReadAllBytes($saved) } else { [Text.UTF8Encoding]::new($false).GetBytes($text) }
      $operations += @{ entry=$entry; bytes=$bytes; remove=(-not $entry.exists -and -not $text); expected=$currentDigest }
    } else {
      if ($currentDigest -cne $entry.afterDigest -and $currentDigest -cne $entry.digest) { throw 'GSSETUP: 관리 파일에 외부 변경이 있어 자동 복원을 중단했습니다. 현재 파일과 백업을 확인해 주세요.' }
      $operations += @{ entry=$entry; bytes=$null; remove=(-not $entry.exists); expected=$currentDigest }
    }
  }
  foreach ($operation in $operations) {
    $entry=$operation.entry; $saved=Join-Path $Transaction $entry.saved
    if ((Get-GSCodeSetupDigest $entry.path) -cne $operation.expected) { throw 'GSSETUP: 복원 직전 설정이 변경되었습니다. 현재 설정과 백업을 확인해 주세요.' }
    if ($entry.kind -in @('json','toml','dotenv','file')) {
      $bytes = if ($entry.kind -eq 'file' -and $entry.exists) { [IO.File]::ReadAllBytes($saved) } else { $operation.bytes }
      Set-GSCodeSetupAtomicFile $entry.path $bytes -Remove:$operation.remove
    } else {
      # 전용 디렉터리도 복사 완료 후 이름을 교체한다. 실패하면 원래 디렉터리를 되돌린다.
      $parent = [IO.Path]::GetDirectoryName($entry.path)
      # 긴 플러그인 경로에 접미사를 더하지 않도록 짧은 형제 이름을 사용한다.
      $staging = Join-Path $parent ([IO.Path]::GetRandomFileName())
      $retained = Join-Path $parent ([IO.Path]::GetRandomFileName())
      if ((Test-Path -LiteralPath $staging) -or (Test-Path -LiteralPath $retained)) { throw 'GSSETUP: 복원 임시 경로가 사용 중입니다. 다시 시도해 주세요.' }
      $null = Assert-GSCodeDirectory $parent
      if ($entry.exists) { Copy-Item -LiteralPath $saved -Destination $staging -Recurse -Force }
      $swapped = $false
      try {
        if (Test-Path -LiteralPath $entry.path) { Move-Item -LiteralPath $entry.path -Destination $retained }
        if ($entry.exists) { Move-Item -LiteralPath $staging -Destination $entry.path }
        $swapped = $true
      } catch {
        if ((Test-Path -LiteralPath $retained) -and -not (Test-Path -LiteralPath $entry.path)) { Move-Item -LiteralPath $retained -Destination $entry.path }
        throw
      } finally {
        foreach ($temporary in @($staging) + @($retained | Where-Object { $swapped })) {
          # 검증한 관리 경로의 같은 부모 아래 고유한 이름만 정리한다.
          if ([IO.Path]::GetDirectoryName($temporary) -ne $parent -or [IO.Path]::GetFileName($temporary) -notmatch '^[a-z0-9]{8}\.[a-z0-9]{3}$') { throw 'GSSETUP: 복원 임시 경로를 확인하지 못했습니다.' }
          Assert-GSCodeSetupConnectionPath $temporary
          if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Recurse -Force }
        }
      }
    }
  }
}

function Assert-GSCodeSetupClientUnchanged([string]$Transaction, [string]$Client) {
  $state = Get-GSCodeSetupTransaction $Transaction
  foreach ($entry in @($state.entries | Where-Object { $_.client -eq $Client -and $_.kind -in @('json','toml','dotenv') })) {
    if ((Get-GSCodeSetupDigest $entry.path) -cne $entry.afterDigest) { throw 'GSSETUP: 백업 후 AI 설정이 변경되었습니다. 현재 설정을 보존하고 설치를 중단했습니다.' }
  }
}

function Set-GSCodeSetupConnection([string]$Root, [string]$Client, [string]$Transaction) {
  $state = Get-GSCodeSetupTransaction $Transaction
  if ([IO.Path]::GetFullPath($Root) -ne $state.plan.root -or $Client -notin $state.plan.clients.Split(',') -or (Get-GSCodeSetupSafeUrl (Get-GSCodeConfig $Root).mcpUrl) -cne $state.plan.next) { throw 'GSSETUP: 연결 전환 대상이 바뀌었습니다. 설치를 다시 시작해 주세요.' }
  Assert-GSCodeSetupClientUnchanged $Transaction $Client
  $homes = Get-GSCodeSetupHomes
  try {
  if ($Client -eq 'codex') {
    $path = Join-Path $homes.codex 'config.toml'
    $text = Get-GSCodeSetupText $path
    $block = Get-GSCodeSetupTomlBlock $text 'mcp_servers.gscode-start'
    if ($block) { Set-GSCodeSetupAtomicFile $path ([Text.UTF8Encoding]::new($false).GetBytes($text.Remove($block.Index, $block.Length))) }
  } else {
    $path = $homes.claudeConfig
    $text = Get-GSCodeSetupText $path
    $settingsPath = Join-Path $homes.claude 'settings.json'
    $settingsText = Get-GSCodeSetupText $settingsPath
    $settings = if ($settingsText) { ConvertFrom-GSCodeSetupJson $settingsText } else { $null }
    $pluginUrl = if ($null -ne $settings) { Get-GSCodeSetupJsonSlot $settings @('pluginConfigs','gscode@gscode-start-claude','options','server_url') } else { @{exists=$false} }
    if ($text) {
      $json = ConvertFrom-GSCodeSetupJson $text
      if ((Get-GSCodeSetupJsonSlot $json @('mcpServers')).exists) {
        Set-GSCodeSetupJsonSlot $json @('mcpServers','gscode-start-claude') @{exists=$false;value=$null}
        Set-GSCodeSetupAtomicFile $path ([Text.UTF8Encoding]::new($false).GetBytes(($json | ConvertTo-Json -Depth 100)))
      }
    }
    if ($pluginUrl.exists) {
      Set-GSCodeSetupJsonSlot $settings @('pluginConfigs','gscode@gscode-start-claude','options','server_url') @{exists=$true;value=$state.plan.next}
      Set-GSCodeSetupAtomicFile $settingsPath ([Text.UTF8Encoding]::new($false).GetBytes(($settings | ConvertTo-Json -Depth 100)))
    }
  }
  } finally { Save-GSCodeSetupCheckpoint $Transaction $Client }
}

Export-ModuleMember -Function *-GSCodeSetup*
