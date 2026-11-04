$ErrorActionPreference = 'Stop'
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Wsl.psm1') -Force
  exit (Invoke-GSCodeWslWorker)
} catch {
  # 로컬 설치기의 종료 코드로만 전달한다. 원문 출력은 AI 인증 정보·설치 로그에 합치지 않는다.
  exit 1
}
