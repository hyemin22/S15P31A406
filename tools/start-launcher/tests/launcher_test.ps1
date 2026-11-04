$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('gscode-launcher-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $testRoot
$passed = 0
function Check([string]$Name, [scriptblock]$Test) {
  try { & $Test; $script:passed++; Write-Host "PASS $Name" } catch { throw "$Name : $($_.Exception.Message)" }
}
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "expected [$Expected], got [$Actual]" } }
function Reject([scriptblock]$Action) { $failed = $false; try { & $Action | Out-Null } catch { $failed = $true }; if (-not $failed) { throw 'Expected rejection' } }
Check '설치·실행·개발 인계 진입점의 PowerShell 구문 검사' {
  foreach ($file in (Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '../windows') -File)) {
    $tokens = $null; $parseErrors = $null
    $null = [Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$parseErrors)
    if ($parseErrors.Count) { throw ($file.Name + ': ' + ($parseErrors | ForEach-Object { $_.Message } | Out-String)) }
  }
}
$requestId = 'a12e4a15-1e13-4fe8-89f0-02d3c20e7b7e'
Check '한글·공백·특수문자 설명과 저장 전용 옵션' {
  $idea = '한글 매출 + "따옴표" & $(파일)'
  $request = Read-GSCodeRequest ('gscode://plan?requestId=' + $requestId + '&idea=' + [Uri]::EscapeDataString($idea) + '&saveOnly=true')
  Equal $request.idea $idea
  Equal $request.saveOnly $true
}
Check 'URLSearchParams 공백 인코딩' {
  Equal (Read-GSCodeRequest ('gscode://plan?requestId=' + $requestId + '&idea=sales+chart')).idea 'sales chart'
}
Check '기존 앱 주소는 프로젝트 번호만 받음' {
  Equal (Read-GSCodeRequest 'gscode://project?projectId=17').projectId '17'
}
foreach ($bad in @(
  'https://example.com', 'gscode://project?projectId=../1', 'gscode://project?projectId=0',
  'gscode://project?projectId=1&repo=https%3A%2F%2Fexample.com', 'gscode://project?projectId=1&projectId=2',
  'gscode://project/path?projectId=1', 'gscode://user@project?projectId=1', 'gscode://project:9?projectId=1',
  'gscode://project?projectId=1#fragment', 'gscode://project?projectId=%zz',
  ('gscode://plan?requestId=' + $requestId + '&idea=x&saveOnly=yes'),
  ('gscode://plan?requestId=' + $requestId + '&idea=' + ('x' * 501)),
  'gscode://plan?requestId=invalid&idea=x'
)) { Check "실행 주소 거절 $bad" { Reject { Read-GSCodeRequest $bad } } }
Check '기획 재실행은 기존 파일 보존, 요청 내용 변경 거절' {
  $request = Read-GSCodeRequest ('gscode://plan?requestId=' + $requestId + '&idea=sales')
  $first = Get-GSCodeSession $testRoot $request
  Equal ([IO.Path]::GetFileName($first.workspace)) 'sales'
  [IO.File]::WriteAllText((Join-Path $first.workspace 'PLAN.md'), 'existing')
  $second = Get-GSCodeSession $testRoot $request
  Equal $second.workspace $first.workspace
  Equal ([IO.File]::ReadAllText((Join-Path $first.workspace 'PLAN.md'))) 'existing'
  Equal ($second.prompt -match 'get_project') $false
  $request.idea = 'changed'
  Reject { Get-GSCodeSession $testRoot $request }
}
Check '같은 설명의 기획은 UUID별로 분리하고 Codex에 읽을 수 있는 폴더를 전달' {
  Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Desktop.psm1') -Force
  $idea = '월별 매출 대시보드'
  $first = Get-GSCodeSession $testRoot (Read-GSCodeRequest ('gscode://plan?requestId=' + [Guid]::NewGuid().ToString() + '&idea=' + [Uri]::EscapeDataString($idea)))
  $second = Get-GSCodeSession $testRoot (Read-GSCodeRequest ('gscode://plan?requestId=' + [Guid]::NewGuid().ToString() + '&idea=' + [Uri]::EscapeDataString($idea)))
  Equal ([IO.Path]::GetFileName($first.workspace)) $idea
  Equal ($first.workspace -eq $second.workspace) $false
  $uri = [Uri](Get-GSCodeDesktopUri $first.workspace $first.prompt $testRoot)
  $encodedPath = ($uri.Query.TrimStart('?').Split('&')[0] -split '=', 2)[1]
  Equal ([Uri]::UnescapeDataString($encodedPath)) $first.workspace
}
Check '기존 UUID 기획 폴더는 이동하지 않고 기획서를 보존' {
  $legacyRequest = Read-GSCodeRequest ('gscode://plan?requestId=' + [Guid]::NewGuid().ToString() + '&idea=legacy')
  $legacy = Assert-GSCodeDirectory (Join-Path $testRoot ('workspaces/' + $legacyRequest.requestId))
  Write-GSCodeJson (Join-Path $legacy 'GSCode.request.json') $legacyRequest
  [IO.File]::WriteAllText((Join-Path $legacy 'PLAN.md'), 'legacy plan')
  Equal (Get-GSCodeSession $testRoot $legacyRequest).workspace $legacy
  Equal ([IO.File]::ReadAllText((Join-Path $legacy 'PLAN.md'))) 'legacy plan'
}
Check '폴더명은 Windows 금지 문자·예약어·빈 이름·긴 이름을 안전하게 처리' {
  foreach ($name in @('월별/매출: "요약"?', '../outside', 'CON', 'NUL.txt', 'CONIN$', 'LPT¹', '.', '.git', '  ', 'GSCode.workspace.json', ('긴 이름 ' * 30))) {
    $safe = ConvertTo-GSCodeFolderName $name
    Equal (ConvertTo-GSCodeFolderName $safe) $safe
    Equal ($safe -match '[<>:"/\\|?*]') $false
    Equal ($safe.Length -le 60) $true
    $container = Assert-GSCodeDirectory (Join-Path $testRoot ([Guid]::NewGuid().ToString()))
    $path = Get-GSCodeNamedWorkspace $container $name
    Equal ([IO.Path]::GetDirectoryName($path)) $container
    Equal (Get-GSCodeNamedWorkspace $container 'renamed') $path
  }
  Write-GSCodeJson (Join-Path $container 'GSCode.workspace.json') @{ directoryName = '../outside' }
  Reject { Get-GSCodeNamedWorkspace $container 'sample' }
}
Check '셸용 경로에서 따옴표·메타문자를 실행하지 않음' {
  $scriptPath = Join-Path $testRoot "team's & data.ps1"
  $requestPath = Join-Path $testRoot '한글 & request.json'
  $outputPath = Join-Path $testRoot 'received.txt'
  $scriptBody = 'param([string]$SessionFile)' + [Environment]::NewLine + "[IO.File]::WriteAllText('" + $outputPath.Replace("'", "''") + "', " + '$SessionFile' + ')'
  [IO.File]::WriteAllText($scriptPath, $scriptBody)
  $encoded = Get-GSCodeEncodedCommand $scriptPath $requestPath
  & (Join-Path $PSHOME 'powershell.exe') -NoProfile -ExecutionPolicy Bypass -EncodedCommand $encoded
  if ($LASTEXITCODE -ne 0) { throw 'Child process failed' }
  Equal ([IO.File]::ReadAllText($outputPath)) $requestPath
}
Check '기획서 충돌 시 원본 보존과 재실행 멱등' {
  $workspace = Assert-GSCodeDirectory (Join-Path $testRoot 'workspaces/a')
  $repo = Assert-GSCodeDirectory (Join-Path $testRoot 'projects/project-1')
  $planPath = Join-Path $workspace 'PLAN.md'
  [IO.File]::WriteAllText($planPath, 'new plan')
  [IO.File]::WriteAllText((Join-Path $repo 'PLAN.md'), 'existing plan')
  $copy = Copy-GSCodePlan $planPath $repo $testRoot
  Equal ([IO.File]::ReadAllText((Join-Path $repo 'PLAN.md'))) 'existing plan'
  Equal ([IO.File]::ReadAllText($copy)) 'new plan'
  Equal (Copy-GSCodePlan $planPath $repo $testRoot) $copy
  Reject { Copy-GSCodePlan (Join-Path $testRoot 'outside.md') $repo $testRoot }
}
Check '허용된 GitLab 주소만 다운로드' {
  Equal (Get-GSCodeRepositoryUri 'https://gitlab.example.com/apps/a.git' 'https://gitlab.example.com') 'https://gitlab.example.com/apps/a.git'
  foreach ($url in @('file:///C:/repo', 'https://evil.example.com/apps/a.git', 'https://token@gitlab.example.com/apps/a.git', 'https://gitlab.example.com/apps/../a.git', 'https://gitlab.example.com/apps/a.git?token=x', 'https://gitlab.example.com/apps/a.git#x', 'http://gitlab.example.com/apps/a.git', 'https://gitlab.example.com/apps/%2E%2E/a.git')) { Reject { Get-GSCodeRepositoryUri $url 'https://gitlab.example.com' } }
  Reject { Get-GSCodeRepositoryUri 'https://gitlab.example.com/other/a.git' 'https://gitlab.example.com/apps' }
}
Check '폴더 탈출·junction 거절' {
  Reject { Get-GSCodeChildPath $testRoot '../outside' }
  $target = Assert-GSCodeDirectory (Join-Path $testRoot 'target')
  $junction = Join-Path $testRoot 'junction'
  $null = New-Item -ItemType Junction -Path $junction -Target $target
  Reject { Assert-GSCodeDirectory (Join-Path $junction 'child') }
}
Check '같은 작업을 이미 열었으면 새 Codex 창을 만들지 않음' {
  $sessionsRoot = Assert-GSCodeDirectory (Join-Path $testRoot 'sessions')
  $current = Get-Process -Id $PID
  Write-GSCodeJson (Join-Path $sessionsRoot 'duplicate.process.json') @{ processId = $current.Id; startedAt = $current.StartTime.ToUniversalTime().Ticks.ToString() }
  $session = [pscustomobject]@{ workspace = $testRoot; prompt = 'test' }
  Equal (Start-GSCodeSession $testRoot $session 'duplicate') $false
}
if (Test-Path -LiteralPath (Join-Path $env:LOCALAPPDATA 'mkcert/rootCA.pem')) {
  Check '로컬 공개 CA만 프로세스에 합치고 반복 적용 시 중복하지 않음' {
    $previousCa = $env:CODEX_CA_CERTIFICATE
    try {
      $caRoot = Assert-GSCodeDirectory (Join-Path $testRoot 'local-ca-check')
      Write-GSCodeJson (Join-Path $caRoot 'bundle.json') @{ portalUrl = 'https://gscode.localhost:5173'; mcpUrl = 'http://localhost:8080/mcp'; gitlabUrl = 'https://gitlab.example.com' }
      Set-GSCodeLocalCa $caRoot
      Equal (Test-Path -LiteralPath $env:CODEX_CA_CERTIFICATE) $true
      $firstCa = [IO.File]::ReadAllText($env:CODEX_CA_CERTIFICATE)
      Equal ($firstCa -match 'PRIVATE KEY') $false
      Set-GSCodeLocalCa $caRoot
      Equal ([IO.File]::ReadAllText($env:CODEX_CA_CERTIFICATE)) $firstCa
    } finally { $env:CODEX_CA_CERTIFICATE = $previousCa }
  }
}
Write-Host "$passed tests passed; fixtures: $testRoot"
