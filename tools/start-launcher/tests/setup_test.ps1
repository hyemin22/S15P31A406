$ErrorActionPreference = 'Stop'
$launcherRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$build = Get-Content -LiteralPath (Join-Path $launcherRoot 'build/latest-build.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$expectedVersion = (Get-Content -LiteralPath (Join-Path $build.payload 'launcher.json') -Raw -Encoding UTF8 | ConvertFrom-Json).version
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-setup-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixture
$module = Import-Module (Join-Path $launcherRoot 'windows/GSCode.Setup.psm1') -Force -PassThru
& $module { function script:Get-GSCodeSetupOwner { return '' } }
$fresh = Join-Path $fixture 'not-created'
if ((Get-GSCodeSetupInstallation $fresh).state -ne 'absent' -or (Test-Path -LiteralPath $fresh)) { throw 'Inspection changed an absent installation' }
Write-Host 'PASS 최초 설치 탐지는 설치 폴더를 만들지 않음'
$target = Join-Path $fixture 'installed'
Copy-Item -LiteralPath $build.payload -Destination $target -Recurse
Write-GSCodeSetupRecord $target 'codex'
Write-GSCodeSetupRecord $target 'claude'
$record = Get-Content -LiteralPath (Join-Path $target 'installation.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if (($record.clients -join ',') -ne 'claude,codex') { throw 'Existing client was lost' }
if ($record.launcherVersion -ne $expectedVersion -or -not $record.pluginVersion) { throw 'Independent versions missing' }
Write-Host 'PASS 두 AI 설치 기록 병합과 독립 버전 기록'

$inspection = Get-GSCodeSetupInstallation $target
if ($inspection.state -ne 'installed' -or $inspection.version -ne $expectedVersion -or $inspection.clients -ne 'claude,codex') { throw 'Installed state was not detected' }
$runtime = Join-Path $target 'windows/Open-Uri.ps1'
Remove-Item -LiteralPath $runtime
if ((Get-GSCodeSetupInstallation $target).state -ne 'damaged') { throw 'Incomplete installation was treated as absent' }
Copy-Item -LiteralPath (Join-Path $build.payload 'windows/Open-Uri.ps1') -Destination $runtime
Write-Host 'PASS 정상·손상 설치를 신규 설치와 구분'

[IO.File]::WriteAllText((Join-Path $target 'installation.json'), '{broken-record')
Write-GSCodeSetupRecord $target 'codex'
if ((Get-GSCodeSetupInstallation $target).clients -ne 'codex') { throw 'Corrupt installation record could not be repaired' }
Write-Host 'PASS 손상된 설치 기록을 선택한 AI로 복구'

function Reject([scriptblock]$Action) { $rejected=$false; try { & $Action } catch { $rejected=$true }; if (-not $rejected) { throw 'Unsafe operation accepted' } }
Reject { Write-GSCodeSetupRecord $target 'codex,unknown' }
Write-Host 'PASS 지원하지 않는 AI 설치 기록 거절'
$newTarget = Join-Path $fixture 'new-target'
$null = Assert-GSCodeSetupTarget $build.payload $newTarget
$badConfig = Get-Content -LiteralPath (Join-Path $target 'bundle.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$badConfig.mcpUrl = 'https://other.example.com/mcp'
[IO.File]::WriteAllText((Join-Path $target 'bundle.json'), ($badConfig | ConvertTo-Json -Depth 30))
Reject { Assert-GSCodeSetupTarget $build.payload $target }
Write-Host 'PASS 다른 서버의 기존 설치를 덮어쓰지 않음'
Reject { Assert-GSCodeSetupTarget $build.payload $target -ForRemoval }
& $module { param($Value) $script:SetupTestOwner = $Value; function script:Get-GSCodeSetupOwner { return $script:SetupTestOwner } } $target
Reject { Assert-GSCodeSetupTarget $build.payload $target }
$null = Assert-GSCodeSetupTarget $build.payload $target -ForRemoval
[IO.File]::WriteAllText((Join-Path $target 'bundle.json'), '{broken-bundle')
if ((Get-GSCodeSetupInstallation $target).state -ne 'damaged') { throw 'Corrupt bundle was not detected' }
$null = Assert-GSCodeSetupTarget $build.payload $target
Write-Host 'PASS 소유한 설치의 손상된 bundle.json 복구 허용과 다른 서버 거절'
& $module { function script:Get-GSCodeSetupOwner { return '' } }
Reject { Assert-GSCodeSetupTarget $build.payload $target }
Write-Host 'PASS 제거는 소유한 설치만 허용하고 서버 전환을 수행하지 않음'

$outside = Join-Path $fixture 'outside'
$linked = Join-Path $fixture 'linked-target'
$null = New-Item -ItemType Directory -Path $outside, $linked
$null = New-Item -ItemType Junction -Path (Join-Path $linked 'windows') -Target $outside
Reject { Assert-GSCodeSetupTarget $build.payload $linked }
Reject { Get-GSCodeSetupInstallation $linked }
Write-Host 'PASS 연결 폴더를 통한 관리 경로 이탈 거절'
Write-Host ('9 setup scenarios passed; fixtures: ' + $fixture)
