param([string]$BundlePath = (Join-Path $PSScriptRoot '../../../deployment/backend/build/test-artifacts/GSCode-Start-Windows.zip'))
$ErrorActionPreference = 'Stop'
$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-bundle-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixtureRoot
Expand-Archive -LiteralPath $BundlePath -DestinationPath $fixtureRoot
Import-Module (Join-Path $fixtureRoot 'windows/GSCode.Launcher.psm1') -Force
$config = Assert-GSCodeBundle $fixtureRoot
if ($config.version -ne (Get-Content -LiteralPath (Join-Path $fixtureRoot 'plugins/gscode/plugin.json') -Raw -Encoding UTF8 | ConvertFrom-Json).version) { throw 'Unexpected plugin version' }
$managed = @($config.files.PSObject.Properties)
Write-Host ('PASS API가 반환한 설치 ZIP과 파일별 체크섬: ' + $managed.Count + ' files')
$path = Join-Path $fixtureRoot 'plugins/gscode/plugin.json'
[IO.File]::AppendAllText($path, 'tampered')
$rejected = $false
try { Assert-GSCodeBundle $fixtureRoot | Out-Null } catch { $rejected = $true }
if (-not $rejected) { throw 'Damaged bundle accepted' }
Write-Host 'PASS 설치 파일 손상 시 실행 거절'
Write-Host ('2 bundle scenarios passed; fixtures: ' + $fixtureRoot)
