param(
  [string]$MakensisPath = 'makensis',
  [string]$BundlePath = 'deployment/backend/build/launcher-bundle/gscode-start.zip',
  [string]$OutputDirectory = 'release/launcher'
)
$ErrorActionPreference = 'Stop'
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$version = (Get-Content -LiteralPath (Join-Path $launcherRoot 'launcher.json') -Raw -Encoding UTF8 | ConvertFrom-Json).version
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw '도우미 릴리스 버전을 확인하세요.' }
$urls = @{}
foreach ($name in @('LAUNCHER_PORTAL_URL', 'LAUNCHER_MCP_URL', 'LAUNCHER_GITLAB_URL')) {
  $value = [Environment]::GetEnvironmentVariable($name)
  $uri = $null
  if (-not [Uri]::TryCreate($value, [UriKind]::Absolute, [ref]$uri) -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.Host -in @('localhost', '127.0.0.1', '::1') -or $uri.Host.EndsWith('.localhost')) { throw ('운영용 공개 주소 CI 변수를 확인하세요: ' + $name) }
  $urls[$name] = $value
}
& (Join-Path $launcherRoot 'build-installer.ps1') -MakensisPath $MakensisPath -BundlePath $BundlePath -OutputDirectory $OutputDirectory -OutputName ('GSCode-Setup-' + $version + '.exe') -PortalUrl $urls.LAUNCHER_PORTAL_URL -McpUrl $urls.LAUNCHER_MCP_URL -GitLabUrl $urls.LAUNCHER_GITLAB_URL
