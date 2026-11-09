$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.SetupResume.psm1') -Force
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-resume-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $fixture
$source = Join-Path $fixture 'download.exe'
$target = Join-Path $fixture '설치 위치'
$cache = Join-Path $fixture 'resume'
$result = Join-Path $fixture 'result.ini'
$exe = Join-Path $cache 'GSCode-Setup.exe'
$statePath = Join-Path $cache 'resume.json'
$shortcutPath = Join-Path $fixture '설치 계속.lnk'
[IO.File]::WriteAllText($source, 'fixture installer, never executed')
function Assert-Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw ('Expected [' + $Expected + '], got [' + $Actual + ']') } }
function Reject([scriptblock]$Action) { $rejected = $false; try { & $Action } catch { $rejected = $true }; Assert-Equal $rejected $true }

Save-GSCodeSetupResume $source $target 'codex,claude' $cache $result -ShortcutPath $shortcutPath
$state = Get-Content -LiteralPath $statePath -Raw -Encoding UTF8 | ConvertFrom-Json
Assert-Equal $state.installRoot $target
Assert-Equal ($state.clients -join ',') 'claude,codex'
Assert-Equal ((Get-FileHash -LiteralPath $exe).Hash) ((Get-FileHash -LiteralPath $source).Hash)
Assert-Equal ([IO.File]::ReadAllText($result).Contains(('command="' + $exe + '" /RESUME'))) $true
Remove-Item -LiteralPath $source
Read-GSCodeSetupResume $exe $cache $result
Assert-Equal ([IO.File]::ReadAllText($result).Contains(('installRoot=' + $target))) $true
Write-Host 'PASS 다운로드 원본 삭제 후에도 같은 EXE·한글 설치 경로·두 AI 선택 복원'

$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($shortcutPath)
Assert-Equal $shortcut.TargetPath $exe
Assert-Equal $shortcut.Arguments '/RESUME'
$null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shortcut)
$null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shell)
Save-GSCodeSetupResume $exe $target 'claude' $cache $result -ShortcutPath $shortcutPath
Read-GSCodeSetupResume $exe $cache $result
Assert-Equal ([IO.File]::ReadAllText($result).Contains('clients=claude')) $true
Write-Host 'PASS 보관한 EXE에서 추가 재부팅 준비와 선택 도구 갱신'

$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($shortcutPath)
$shortcut.TargetPath = Join-Path $fixture 'user-owned.exe'
$shortcut.Save()
$null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shortcut)
$null = [Runtime.InteropServices.Marshal]::ReleaseComObject($shell)
$shortcutHash = (Get-FileHash -LiteralPath $shortcutPath).Hash
Reject { Save-GSCodeSetupResume $exe $target 'claude' $cache $result -ShortcutPath $shortcutPath }
Assert-Equal (Get-FileHash -LiteralPath $shortcutPath).Hash $shortcutHash
Remove-GSCodeSetupResume $cache -ShortcutPath $shortcutPath
Assert-Equal (Get-FileHash -LiteralPath $shortcutPath).Hash $shortcutHash
Remove-Item -LiteralPath $shortcutPath
[IO.File]::WriteAllText($source, 'fixture installer, never executed')
Save-GSCodeSetupResume $source $target 'claude' $cache $result -ShortcutPath $shortcutPath
Write-Host 'PASS 클릭 재개 바로가기 생성·반복 준비와 사용자가 바꾼 바로가기 덮어쓰기·삭제 방지'

Reject { Save-GSCodeSetupResume $exe $target '' $cache $result }
Reject { Save-GSCodeSetupResume $exe $target 'codex,unknown' $cache $result }
Reject { Save-GSCodeSetupResume $exe 'relative-path' 'codex' $cache $result }
Reject { Read-GSCodeSetupResume (Join-Path $fixture 'other.exe') $cache $result }
Reject { Save-GSCodeSetupResume $exe $target 'codex' (Join-Path $fixture ('x' * 240)) $result }
Write-Host 'PASS 잘못된 선택·상대 설치 경로·다른 EXE·긴 RunOnce 명령 거절'

$saved = [IO.File]::ReadAllText($statePath)
[IO.File]::WriteAllText($exe, 'damaged')
Reject { Read-GSCodeSetupResume $exe $cache $result }
[IO.File]::WriteAllText($exe, 'fixture installer, never executed')
foreach ($invalid in @('{broken', '{"formatVersion":2}', $saved.Replace('claude', 'unknown'))) {
  [IO.File]::WriteAllText($statePath, $invalid)
  Reject { Read-GSCodeSetupResume $exe $cache $result }
}
[IO.File]::WriteAllText($statePath, $saved)
Write-Host 'PASS EXE 체크섬·상태 형식·저장된 선택 변조 거절'

$outside = Join-Path $fixture 'outside'
$linked = Join-Path $fixture 'linked'
$null = New-Item -ItemType Directory -Path $outside
$null = New-Item -ItemType Junction -Path $linked -Target $outside
Reject { Save-GSCodeSetupResume $exe $target 'codex' $linked $result }
Reject { Save-GSCodeSetupResume $exe (Join-Path $linked 'target') 'codex' $cache $result }
Assert-Equal (@(Get-ChildItem -LiteralPath $outside).Count) 0
Write-Host 'PASS 연결 폴더를 통한 재개 캐시·설치 위치 이탈 차단'

Remove-GSCodeSetupResume $cache -ShortcutPath $shortcutPath
Assert-Equal (Test-Path -LiteralPath $statePath) $false
Assert-Equal (Test-Path -LiteralPath $exe) $false
Assert-Equal (Test-Path -LiteralPath $shortcutPath) $false
Remove-GSCodeSetupResume $cache -ShortcutPath $shortcutPath
Write-Host 'PASS 완료 후 상태·실행하지 않은 캐시 정리와 반복 정리'
Write-Host ('Setup resume scenarios passed; fixtures: ' + $fixture)
