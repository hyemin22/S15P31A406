# 로컬 측정용: 포트로 찾은 서버 프로세스(bootRun의 java)의 누적 CPU 시간과 메모리를 주기적으로 CSV에 남깁니다.
# 보고서가 단계별 CPU 사용량(코어)과 요청 1건당 CPU 시간(ms)을 계산합니다. 읽기만 하고 아무것도 바꾸지 않습니다.
# 사용: powershell -File sample-process.ps1 -Targets "auth=8082,deployment=8080" -Out server.csv
#       <Out>.stop 파일이 생기면 끝납니다(run.sh가 만듭니다).
param(
  [Parameter(Mandatory = $true)][string]$Targets,
  [Parameter(Mandatory = $true)][string]$Out,
  [double]$IntervalSec = 2
)
$ErrorActionPreference = 'Stop'
$pids = @{}
foreach ($pair in $Targets.Split(',')) {
  $name, $port = $pair.Split('=')
  $conn = Get-NetTCPConnection -LocalPort ([int]$port) -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($null -eq $conn) { Write-Warning "$name($port) 포트를 듣는 프로세스가 없어 건너뜁니다."; continue }
  $pids[$name] = $conn.OwningProcess
}
'ts_ms,target,cpu_s,mem_bytes,threads' | Out-File -FilePath $Out -Encoding ascii
$stop = "$Out.stop"
while (-not (Test-Path $stop)) {
  $ts = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
  foreach ($name in $pids.Keys) {
    try {
      $p = Get-Process -Id $pids[$name]
      "$ts,$name,$($p.TotalProcessorTime.TotalSeconds),$($p.WorkingSet64),$($p.Threads.Count)" | Out-File -FilePath $Out -Append -Encoding ascii
    } catch {
      "$ts,$name,,,," | Out-File -FilePath $Out -Append -Encoding ascii
    }
  }
  Start-Sleep -Milliseconds ([int]($IntervalSec * 1000))
}
Remove-Item $stop -ErrorAction SilentlyContinue
