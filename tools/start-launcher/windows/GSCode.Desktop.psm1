
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1')

function Set-GSCodeDesktopLocalCa([string]$Root) {
  $config = Get-GSCodeConfig $Root
  if (([Uri]$config.portalUrl).Host -notin @('localhost', '127.0.0.1', 'gscode.localhost') -or ([Uri]$config.mcpUrl).Host -notin @('localhost', '127.0.0.1')) { return $false }
  $bundlePath = Join-Path $Root 'local-ca.pem'
  if (-not $env:CODEX_CA_CERTIFICATE -or [IO.Path]::GetFullPath($env:CODEX_CA_CERTIFICATE) -ne [IO.Path]::GetFullPath($bundlePath)) { return $false }
  # 앱은 URL을 연 프로세스의 환경을 받지 않을 수 있다. 공식 Codex dotenv의 CA 한 키만 설정한다.
  $codexHome = if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $env:USERPROFILE '.codex' }
  $dotenvPath = Join-Path $codexHome '.env'
  $null = Assert-GSCodeDirectory $codexHome
  if ((Test-Path -LiteralPath $dotenvPath) -and ((Get-Item -LiteralPath $dotenvPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Codex 환경 설정이 연결 파일이에요. 담당자에게 로컬 인증서 설정을 확인해 주세요.' }
  $text = if (Test-Path -LiteralPath $dotenvPath) { [IO.File]::ReadAllText($dotenvPath) } else { '' }
  $caMatches = [regex]::Matches($text, '(?m)^[ \t]*(?:export[ \t]+)?CODEX_CA_CERTIFICATE[ \t]*=([^\r\n]*)')
  if ($caMatches.Count -gt 1) { throw 'Codex 로컬 인증서 설정이 중복돼 있어요. 담당자에게 확인해 주세요.' }
  if ($caMatches.Count -eq 1) {
    $previous = $caMatches[0].Groups[1].Value.Trim().Trim('"').Trim("'")
    if ($previous -and [IO.Path]::GetFullPath($previous) -eq [IO.Path]::GetFullPath($bundlePath)) { return $false }
    if ($previous) {
      if (-not (Test-Path -LiteralPath $previous -PathType Leaf)) { throw 'Codex에서 사용하던 공개 인증서를 찾지 못했어요. 기존 인증서 설정을 확인해 주세요.' }
      $previousCa = [IO.File]::ReadAllText($previous)
      if ($previousCa -notmatch '-----BEGIN CERTIFICATE-----' -or $previousCa -match 'PRIVATE KEY') { throw '기존 Codex 설정에는 공개 CA 인증서만 사용할 수 있어요.' }
      $bundle = [IO.File]::ReadAllText($bundlePath)
      if (-not $bundle.Contains($previousCa.Trim())) { [IO.File]::WriteAllText($bundlePath, $previousCa.TrimEnd() + [Environment]::NewLine + $bundle, [Text.UTF8Encoding]::new($false)) }
    }
  }
  $setting = 'CODEX_CA_CERTIFICATE="' + $bundlePath.Replace('\', '/') + '"'
  if ($caMatches.Count) {
    $text = $text.Substring(0, $caMatches[0].Index) + $setting + $text.Substring($caMatches[0].Index + $caMatches[0].Length)
  } else {
    $newline = if ($text.Contains("`r`n")) { "`r`n" } else { [Environment]::NewLine }
    if ($text -and -not $text.EndsWith("`n")) { $text += $newline }
    $text += $setting + $newline
  }
  [IO.File]::WriteAllText($dotenvPath, $text, [Text.UTF8Encoding]::new($false))
  return $true
}

function Set-GSCodeDesktopPolicy([string]$CodexPath, [string]$McpUrl) {
  # 공식 설정 API로 GSCode 관련 키만 원자적으로 수정한다. 인증 파일은 읽지 않는다.
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $CodexPath
  $start.Arguments = 'app-server --listen stdio://'
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardInput = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $process = [Diagnostics.Process]::Start($start)
  $errorTask = $process.StandardError.ReadToEndAsync()
  try {
    function Send-ConfigRequest($Request) {
      $process.StandardInput.WriteLine(($Request | ConvertTo-Json -Depth 15 -Compress))
      $process.StandardInput.Flush()
    }
    function Read-ConfigResponse([int]$Id) {
      $timer = [Diagnostics.Stopwatch]::StartNew()
      while ($timer.ElapsedMilliseconds -lt 30000) {
        $line = $process.StandardOutput.ReadLineAsync()
        if (-not $line.Wait([int][Math]::Max(1, 30000 - $timer.ElapsedMilliseconds))) { throw 'GSSETUP: Codex 설정 준비 시간이 초과됐어요. 다시 실행해 주세요.' }
        if ($null -eq $line.Result) { throw 'GSSETUP: Codex 설정 연결이 종료됐어요. Codex를 업데이트한 뒤 다시 실행해 주세요.' }
        $response = $line.Result | ConvertFrom-Json
        if ($response.PSObject.Properties['id'] -and $response.id -eq $Id) {
          if ($response.PSObject.Properties['error']) { throw 'GSSETUP: Codex가 GSCode 설정을 적용하지 못했어요. 회사 PC 정책과 Codex 버전을 확인해 주세요.' }
          return
        }
      }
      throw 'GSSETUP: Codex 설정 준비 시간이 초과됐어요. 다시 실행해 주세요.'
    }
    Send-ConfigRequest @{ id = 0; method = 'initialize'; params = @{ clientInfo = @{ name = 'gscode_start'; title = 'GSCode Start'; version = '0.4.8' } } }
    Read-ConfigResponse 0
    Send-ConfigRequest @{ method = 'initialized'; params = @{} }
    $edits = @(
      @{ keyPath = 'plugins."gscode@gscode-start".enabled'; value = $true; mergeStrategy = 'upsert' },
      @{ keyPath = 'plugins."gscode@gscode-start".mcp_servers.gscode.enabled'; value = $false; mergeStrategy = 'upsert' },
      @{ keyPath = 'plugins."gscode@gscode".enabled'; value = $false; mergeStrategy = 'upsert' }
    )
    if ($McpUrl) {
      # mcp add는 OAuth 로그인을 바로 시작할 수 있다. 설치는 공개 주소 등록까지만 한다.
      $edits += @{ keyPath = 'mcp_servers.gscode-start.url'; value = $McpUrl; mergeStrategy = 'upsert' }
    }
    Send-ConfigRequest @{
      id = 1
      method = 'config/batchWrite'
      params = @{
        edits = $edits
      }
    }
    Read-ConfigResponse 1
  } finally {
    try { $process.StandardInput.Close() } catch { }
    if (-not $process.WaitForExit(3000)) { $process.Kill() }
    $process.Dispose()
  }
}

function Get-GSCodeDesktopUri([string]$Workspace, [string]$Prompt, [string]$Root) {
  $fullPath = [IO.Path]::GetFullPath($Workspace)
  if (-not [IO.Path]::IsPathRooted($Workspace) -or -not (Test-Path -LiteralPath $fullPath -PathType Container)) { throw '작업 폴더를 확인하지 못했어요.' }
  if ([string]::IsNullOrWhiteSpace($Prompt)) { throw '시작 문구가 비어 있어요.' }
  # 이미 실행 중인 앱은 도우미 환경 변수를 받지 않으므로, 확인할 위치를 데이터로 전달한다.
  $context = ConvertTo-Json -InputObject @{ root = [IO.Path]::GetFullPath($Root) } -Compress
  $text = '[@GSCode](plugin://gscode@gscode-start) ' + $Prompt + [Environment]::NewLine + '시작 도우미 정보(JSON): ' + $context
  return 'codex://new?path=' + [Uri]::EscapeDataString($fullPath) + '&prompt=' + [Uri]::EscapeDataString($text)
}

function Open-GSCodeDesktop([string]$Workspace, [string]$Prompt, [string]$Root) {
  $uri = Get-GSCodeDesktopUri $Workspace $Prompt $Root
  # URL은 셸 명령이나 cmd /c로 조합하지 않고 Windows URL 연결에 직접 전달한다.
  Start-Process -FilePath $uri -ErrorAction Stop
}

Export-ModuleMember -Function *-GSCodeDesktop*
