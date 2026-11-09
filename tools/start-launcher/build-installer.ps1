param(
  [Parameter(Mandatory)][string]$MakensisPath,
  [string]$BackendJarPath,
  [string]$BundlePath,
  [string]$OutputDirectory,
  [ValidatePattern('^GSCode-Setup(?:-\d+\.\d+\.\d+)?\.exe$')][string]$OutputName = 'GSCode-Setup.exe',
  [string]$ConfigPath,
  [string]$PortalUrl,
  [string]$McpUrl,
  [string]$GitLabUrl
)
$ErrorActionPreference = 'Stop'
$repository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$settings = @{}
if ($ConfigPath) {
  foreach ($line in (Get-Content -LiteralPath $ConfigPath -Encoding UTF8)) {
    if ($line -match '^(MCP_PORTAL_URL|MCP_RESOURCE_URL|GITLAB_BASE_URL)=(.*)$') { $settings[$Matches[1]] = $Matches[2].Trim() }
  }
}
if (-not $PortalUrl) { $PortalUrl = $settings['MCP_PORTAL_URL'] }
if (-not $McpUrl) { $McpUrl = $settings['MCP_RESOURCE_URL'] }
if (-not $GitLabUrl) { $GitLabUrl = $settings['GITLAB_BASE_URL'] }
foreach ($value in @($PortalUrl, $McpUrl, $GitLabUrl)) {
  $uri = $null
  if (-not [Uri]::TryCreate($value, [UriKind]::Absolute, [ref]$uri) -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or ($uri.Scheme -ne 'https' -and -not ($uri.Scheme -eq 'http' -and $uri.Host -in @('localhost', '127.0.0.1')))) { throw '설치기에 포함할 공개 연결 주소를 확인해 주세요.' }
}
$buildRoot = Join-Path $PSScriptRoot ('build/installer-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $buildRoot
$sourceZip = Join-Path $repository 'deployment/backend/build/launcher-bundle/gscode-start.zip'
if ($BundlePath -and $BackendJarPath) { throw 'BundlePath와 BackendJarPath는 함께 지정할 수 없습니다.' }
if ($BundlePath) { $sourceZip = [IO.Path]::GetFullPath($BundlePath) }
if ($BackendJarPath) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $jar = [IO.Compression.ZipFile]::OpenRead([IO.Path]::GetFullPath($BackendJarPath))
  try {
    $entry = $jar.GetEntry('BOOT-INF/classes/launcher/gscode-start.zip')
    if (-not $entry) { throw '백엔드 JAR에 도우미 묶음이 없습니다.' }
    $sourceZip = Join-Path $buildRoot 'gscode-start.zip'
    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $sourceZip)
  } finally { $jar.Dispose() }
}
if (-not (Test-Path -LiteralPath $sourceZip)) { throw '먼저 gradlew :deployment:launcherBundle을 실행하세요.' }
$payload = Join-Path $buildRoot 'payload'
Expand-Archive -LiteralPath $sourceZip -DestinationPath $payload
Get-ChildItem -LiteralPath $payload -Filter '*.cmd' -File | Remove-Item -Force
$catalogPath = Join-Path $payload 'plugins/.agents/plugins/marketplace.json'
$catalog = Get-Content -LiteralPath $catalogPath -Raw -Encoding UTF8 | ConvertFrom-Json
$catalog.name = 'gscode-start'
$catalog.plugins[0].policy.authentication = 'ON_USE'
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText($catalogPath, ($catalog | ConvertTo-Json -Depth 30), $utf8)
$launcher = Get-Content -LiteralPath (Join-Path $payload 'launcher.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$plugin = Get-Content -LiteralPath (Join-Path $payload 'plugins/gscode/plugin.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$hashes = [ordered]@{}
$payloadPrefix = [IO.Path]::GetFullPath($payload).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
foreach ($file in (Get-ChildItem -LiteralPath $payload -File -Recurse -Force | Sort-Object FullName)) {
  $relative = $file.FullName.Substring($payloadPrefix.Length).Replace('\', '/')
  if ($relative -match '^(windows/|plugins/)') { $hashes[$relative] = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
}
$manifest = [ordered]@{
  schemaVersion = 1; version = $plugin.version; launcherVersion = $launcher.version
  protocolVersion = $launcher.protocolVersion; capabilities = @($launcher.capabilities)
  portalUrl = $PortalUrl.TrimEnd('/'); mcpUrl = $McpUrl.TrimEnd('/'); gitlabUrl = $GitLabUrl.TrimEnd('/')
  files = $hashes
}
[IO.File]::WriteAllText((Join-Path $payload 'bundle.json'), ($manifest | ConvertTo-Json -Depth 30), $utf8)
Import-Module (Join-Path $payload 'windows/GSCode.Launcher.psm1') -Force
$null = Assert-GSCodeBundle $payload

# 생성 파일에 들어가는 경로는 관리 파일로만 제한한다. 사용자 작업 폴더는 포함하지 않는다.
function Quote-Nsis([string]$Value) { return $Value.Replace('$', '$$').Replace('"', '$\"') }
$backup = @(); $install = @(); $restore = @(); $uninstall = @()
$files = @($hashes.Keys) + @('bundle.json', 'launcher.json', 'installation.json', 'git-identity.json', 'Uninstall.exe')
$index = 0
foreach ($relative in $files) {
  if ($relative -notmatch '^(windows/|plugins/|bundle\.json$|launcher\.json$|installation\.json$|git-identity\.json$|Uninstall\.exe$)' -or $relative.Contains('..')) { throw '관리 파일 경로가 올바르지 않습니다.' }
  $windowsPath = Quote-Nsis ($relative.Replace('/', '\'))
  $separator = $relative.LastIndexOf('/')
  $parent = if ($separator -ge 0) { Quote-Nsis ($relative.Substring(0, $separator).Replace('/', '\')) } else { '' }
  $backup += 'IfFileExists "$INSTDIR\' + $windowsPath + '" 0 backup_skip_' + $index
  $backup += 'CreateDirectory "$PLUGINSDIR\backup\' + $parent + '"'
  $backup += 'CopyFiles /SILENT "$INSTDIR\' + $windowsPath + '" "$PLUGINSDIR\backup\' + $windowsPath + '"'
  $backup += 'IfErrors backup_failed'
  $backup += 'backup_skip_' + $index + ':'
  if ($relative -notin @('installation.json', 'git-identity.json', 'Uninstall.exe')) {
    $install += 'SetOutPath "$INSTDIR\' + $parent + '"'
    $install += 'File "' + (Quote-Nsis (Join-Path $payload $relative)) + '"'
    $install += 'IfErrors install_failed'
  }
  $restore += 'IfFileExists "$PLUGINSDIR\backup\' + $windowsPath + '" restore_' + $index + ' 0'
  $restore += 'Delete "$INSTDIR\' + $windowsPath + '"'
  $restore += 'Goto restore_done_' + $index
  $restore += 'restore_' + $index + ':'
  $restore += 'CopyFiles /SILENT "$PLUGINSDIR\backup\' + $windowsPath + '" "$INSTDIR\' + $windowsPath + '"'
  $restore += 'restore_done_' + $index + ':'
  if ($relative -ne 'Uninstall.exe') { $uninstall += 'Delete "$INSTDIR\' + $windowsPath + '"' }
  $index++
}
foreach ($name in @('backup', 'install', 'restore', 'uninstall')) {
  [IO.File]::WriteAllLines((Join-Path $buildRoot ($name + '.nsh')), (Get-Variable -Name $name -ValueOnly), $utf8)
}
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $repository 'deployment/backend/build/launcher-installer' }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
$null = New-Item -ItemType Directory -Path $OutputDirectory -Force
$output = Join-Path $OutputDirectory $OutputName
$optionPrefix = if ([IO.Path]::DirectorySeparatorChar -eq '\') { '/' } else { '-' }
$compilerArguments = @(
  ($optionPrefix + 'V2'), ($optionPrefix + 'DGS_PAYLOAD=' + $payload),
  ($optionPrefix + 'DGS_PAYLOAD_GLOB=' + (Join-Path $payload '*')),
  ($optionPrefix + 'DGS_GENERATED=' + $buildRoot), ($optionPrefix + 'DGS_OUTPUT=' + $output),
  ($optionPrefix + 'DGS_VERSION=' + $launcher.version), (Join-Path $PSScriptRoot 'installer/GSCode-Setup.nsi')
)
& $MakensisPath @compilerArguments
if ($LASTEXITCODE -ne 0) { throw 'NSIS 설치 파일을 만들지 못했습니다.' }
$metadata = [ordered]@{
  launcherVersion = $launcher.version; pluginVersion = $plugin.version
  portalUrl = $manifest.portalUrl; mcpUrl = $manifest.mcpUrl; gitlabUrl = $manifest.gitlabUrl
  sha256 = (Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
  sourceSha256 = (Get-FileHash -LiteralPath $sourceZip -Algorithm SHA256).Hash.ToLowerInvariant()
}
[IO.File]::WriteAllText([IO.Path]::ChangeExtension($output, '.json'), ($metadata | ConvertTo-Json -Depth 10), $utf8)
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'build/latest-build.json'), (@{ generated = $buildRoot; payload = $payload; output = $output } | ConvertTo-Json), $utf8)
Write-Host ('NSIS 설치기 생성 완료: ' + $output)
Write-Host ('도우미 ' + $launcher.version + ' / 플러그인 ' + $plugin.version)
