$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Desktop.psm1') -Force
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-desktop-ca-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $testRoot
$passed = 0
function Check([string]$Name, [scriptblock]$Test) {
  try { & $Test; $script:passed++; Write-Host "PASS $Name" } catch { throw "$Name : $($_.Exception.Message)" }
}
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action | Out-Null } catch { $failed = $true }; if (-not $failed) { throw 'Expected rejection' } }
$oldHome = $env:CODEX_HOME
$oldCa = $env:CODEX_CA_CERTIFICATE
$root = Assert-GSCodeDirectory (Join-Path $testRoot 'launcher')
$env:CODEX_HOME = Assert-GSCodeDirectory (Join-Path $testRoot 'codex-home')
$env:CODEX_CA_CERTIFICATE = Join-Path $root 'local-ca.pem'
$dotenv = Join-Path $env:CODEX_HOME '.env'
$localConfig = @{ version = '0.4.2'; portalUrl = 'https://gscode.localhost:5173'; mcpUrl = 'http://localhost:8080/mcp'; gitlabUrl = 'https://gitlab.example.test'; files = @{} }
$utf8 = [Text.UTF8Encoding]::new($false)
$publicCa = "-----BEGIN CERTIFICATE-----`nLOCAL-PUBLIC-FIXTURE`n-----END CERTIFICATE-----`n"
Write-GSCodeJson (Join-Path $root 'bundle.json') $localConfig
[IO.File]::WriteAllText($env:CODEX_CA_CERTIFICATE, $publicCa, $utf8)
try {
  Check '앱의 공식 dotenv에 공개 CA만 설정하고 재실행 시 재시작을 반복 요구하지 않음' {
    Equal (Set-GSCodeDesktopLocalCa $root) $true
    $first = [IO.File]::ReadAllText($dotenv)
    if (-not $first.Contains($env:CODEX_CA_CERTIFICATE.Replace('\', '/'))) { throw 'CA path missing' }
    Equal (Set-GSCodeDesktopLocalCa $root) $false
    Equal ([IO.File]::ReadAllText($dotenv)) $first
  }
  Check '기존 Codex dotenv의 다른 설정·주석과 공개 CA를 보존' {
    $previousPath = Join-Path $testRoot 'existing-ca.pem'
    $previousCa = "-----BEGIN CERTIFICATE-----`nEXISTING-PUBLIC-FIXTURE`n-----END CERTIFICATE-----`n"
    [IO.File]::WriteAllText($previousPath, $previousCa, $utf8)
    $before = '# existing comment' + "`r`nKEEP_SETTING=fixture-value`r`n`r`nCODEX_CA_CERTIFICATE='" + $previousPath + "'`r`nOTHER_SETTING=kept`r`n"
    [IO.File]::WriteAllText($dotenv, $before, $utf8)
    Equal (Set-GSCodeDesktopLocalCa $root) $true
    $after = [IO.File]::ReadAllText($dotenv)
    if (-not $after.StartsWith("# existing comment`r`nKEEP_SETTING=fixture-value`r`n`r`n") -or -not $after.EndsWith("`r`nOTHER_SETTING=kept`r`n")) { throw 'Unrelated settings changed' }
    $bundle = [IO.File]::ReadAllText($env:CODEX_CA_CERTIFICATE)
    if (-not $bundle.Contains($previousCa.Trim()) -or -not $bundle.Contains($publicCa.Trim())) { throw 'Existing or local public CA lost' }
  }
  Check '중복 CA 설정은 덮어쓰지 않고 중단' {
    $text = "CODEX_CA_CERTIFICATE=first`nCODEX_CA_CERTIFICATE=second`n"
    [IO.File]::WriteAllText($dotenv, $text, $utf8)
    Reject { Set-GSCodeDesktopLocalCa $root }
    Equal ([IO.File]::ReadAllText($dotenv)) $text
  }
  Check '기존 CA 경로가 없으면 Codex 설정을 보존하고 중단' {
    $text = 'CODEX_CA_CERTIFICATE=' + (Join-Path $testRoot 'missing.pem')
    [IO.File]::WriteAllText($dotenv, $text, $utf8)
    Reject { Set-GSCodeDesktopLocalCa $root }
    Equal ([IO.File]::ReadAllText($dotenv)) $text
  }
  Check '개인키를 CA로 읽어 설정하거나 묶음에 복사하지 않음' {
    $privatePath = Join-Path $testRoot 'not-a-ca.pem'
    [IO.File]::WriteAllText($privatePath, '-----BEGIN PRIVATE KEY-----', $utf8)
    $text = 'CODEX_CA_CERTIFICATE=' + $privatePath
    [IO.File]::WriteAllText($dotenv, $text, $utf8)
    Reject { Set-GSCodeDesktopLocalCa $root }
    Equal ([IO.File]::ReadAllText($dotenv)) $text
  }
  Check '운영 서버는 사용자 Codex 환경 설정을 수정하지 않음' {
    $before = [IO.File]::ReadAllText($dotenv)
    $localConfig.portalUrl = 'https://deploy.example.test'
    $localConfig.mcpUrl = 'https://deploy.example.test/mcp'
    Write-GSCodeJson (Join-Path $root 'bundle.json') $localConfig
    Equal (Set-GSCodeDesktopLocalCa $root) $false
    Equal ([IO.File]::ReadAllText($dotenv)) $before
  }
} finally { $env:CODEX_HOME = $oldHome; $env:CODEX_CA_CERTIFICATE = $oldCa }
Write-Host ($passed.ToString() + ' desktop CA tests passed; fixtures: ' + $testRoot)
