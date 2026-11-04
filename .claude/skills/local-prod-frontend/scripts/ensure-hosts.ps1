# local.gscode.co.kr -> 127.0.0.1 hosts 항목을 확인하고, 없으면 관리자 권한 창(UAC)을 띄워 더합니다.
# -CheckOnly: 확인만 합니다. 있으면 종료 코드 0, 없으면 1입니다.
param([switch]$CheckOnly)

# Git Bash 등 파이프로 읽어도 한글이 깨지지 않게 출력을 UTF-8로 둡니다.
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$hostsFile = Join-Path $env:SystemRoot 'System32\drivers\etc\hosts'
$name = 'local.gscode.co.kr'
$pattern = '^\s*127\.0\.0\.1\s+(\S+\s+)*' + [regex]::Escape($name) + '(\s|$)'

function Test-Entry {
  [bool](Select-String -Path $hostsFile -Pattern $pattern -Quiet)
}

if (Test-Entry) {
  Write-Output "OK: hosts에 $name 항목이 있습니다."
  exit 0
}
if ($CheckOnly) {
  Write-Output "MISSING: hosts에 $name 항목이 없습니다."
  exit 1
}

# hosts 파일은 ASCII로 두므로 주석도 영어로 씁니다.
$line = "127.0.0.1 $name # GSCode local frontend on production backend (local-prod-frontend skill)"
$command = "Add-Content -LiteralPath '$hostsFile' -Value ([Environment]::NewLine + '$line') -Encoding ascii"
try {
  Start-Process -FilePath 'powershell.exe' -Verb RunAs -Wait -WindowStyle Hidden `
    -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', $command)
} catch {
  Write-Output "FAILED: 관리자 권한 창을 열지 못했거나 사용자가 거절했습니다. $($_.Exception.Message)"
  exit 1
}

if (Test-Entry) {
  Write-Output "ADDED: hosts에 $name 항목을 더했습니다."
  exit 0
}
Write-Output "FAILED: hosts에 $name 항목이 아직 없습니다. 관리자 권한 창에서 거절했는지 확인합니다."
exit 1
