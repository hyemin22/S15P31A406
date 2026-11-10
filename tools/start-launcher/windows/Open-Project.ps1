param(
  [Parameter(Mandatory = $true)][string]$ProjectId,
  [Parameter(Mandatory = $true)][string]$CloneUrl,
  [string]$PlanPath,
  [ValidateSet('codex', 'claude')][string]$Client = 'codex',
  [string]$ProjectName,
  [switch]$PrepareOnly,
  [string]$WorkspaceRoot
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
$root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
if ($ProjectId -notmatch '^[1-9][0-9]{0,14}$') { throw '프로젝트 번호가 올바르지 않습니다.' }
$handoffFile = Join-Path $root ('handoffs/project-' + $ProjectId + '.json')
if ((-not $PlanPath -or -not $ProjectName) -and (Test-Path -LiteralPath $handoffFile -PathType Leaf)) {
  $handoff = Get-Content -LiteralPath $handoffFile -Raw -Encoding UTF8 | ConvertFrom-Json
  if (-not $PlanPath) { $PlanPath = [string]$handoff.planPath }
  if (-not $ProjectName -and $handoff.PSObject.Properties['projectName']) { $ProjectName = [string]$handoff.projectName }
}
if ($WorkspaceRoot -and -not $PrepareOnly) { throw '현재 작업 폴더 지정은 저장소 준비 모드에서만 사용할 수 있습니다.' }
$repository = Initialize-GSCodeRepository $root $ProjectId $CloneUrl $PlanPath $ProjectName $WorkspaceRoot
if ($PrepareOnly) {
  [pscustomobject]@{ path = $repository.workspace; planPath = $repository.planPath; opened = $false; prepared = $true } | ConvertTo-Json -Compress
  return
}
$planInfo = if ($repository.planPath) { '기획서는 ' + [IO.Path]::GetFileName($repository.planPath) + '에 있어.' } else { '기획서가 있으면 읽고, 없으면 현재 앱과 요청 범위를 먼저 확인해줘.' }
$session = [pscustomobject]@{
  client = $Client
  workspace = $repository.workspace
  prompt = '이 GSCode 앱의 개발을 이어가줘. ' + $planInfo + ' 저장소 루트의 AGENTS.md를 읽고 코드 작성 전 get_rules로 회사 규칙을 확인해줘. 먼저 디자인·레이아웃 시안을 보여 주고 이대로 개발할지 한 번 확인해줘. 이미 승인된 시안이면 반복하지 말고 범위 내 구현·오류 수정·검사를 자율 진행해줘. 별도 구현 계획 승인은 묻지 마. 구현 후 확인용 배포 동의를 받으면 commit·push·배포 요청을 이어서 하고, 성공한 화면의 수정 사항을 확인한 뒤 공개 요청 동의를 받아 바로 심사를 요청해줘. 프로젝트나 GitLab 저장소를 새로 만들지 마.'
}
$opened = Start-GSCodeSession $root $session ('dev-project-' + $ProjectId)
[pscustomobject]@{ path = $repository.workspace; planPath = $repository.planPath; opened = $opened } | ConvertTo-Json -Compress
