param(
  [Parameter(Mandatory = $true)][string]$ProjectId,
  [Parameter(Mandatory = $true)][string]$CloneUrl,
  [string]$PlanPath,
  [ValidateSet('codex', 'claude')][string]$Client = 'codex'
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
$root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
if ($ProjectId -notmatch '^[1-9][0-9]{0,14}$') { throw '프로젝트 번호가 올바르지 않습니다.' }
$handoffFile = Join-Path $root ('handoffs/project-' + $ProjectId + '.json')
if (-not $PlanPath -and (Test-Path -LiteralPath $handoffFile -PathType Leaf)) {
  $handoff = Get-Content -LiteralPath $handoffFile -Raw -Encoding UTF8 | ConvertFrom-Json
  $PlanPath = [string]$handoff.planPath
}
$repository = Initialize-GSCodeRepository $root $ProjectId $CloneUrl $PlanPath
$planInfo = if ($repository.planPath) { '기획서는 ' + [IO.Path]::GetFileName($repository.planPath) + '에 있어.' } else { '기획서가 있으면 읽고, 없으면 현재 앱과 요청 범위를 먼저 확인해줘.' }
$session = [pscustomobject]@{
  client = $Client
  workspace = $repository.workspace
  prompt = '이 GSCode 앱의 개발을 이어가줘. ' + $planInfo + ' 저장소 루트의 AGENTS.md를 읽고 코드 작성 전 get_rules로 회사 규칙을 확인해줘. 먼저 구현 계획을 보여 주고, 내 확인을 받은 뒤 수정해줘. 프로젝트나 GitLab 저장소를 새로 만들지 마.'
}
$opened = Start-GSCodeSession $root $session ('dev-project-' + $ProjectId)
[pscustomobject]@{ path = $repository.workspace; planPath = $repository.planPath; opened = $opened } | ConvertTo-Json -Compress
