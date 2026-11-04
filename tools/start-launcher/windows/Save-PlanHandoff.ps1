param(
  [Parameter(Mandatory = $true)][string]$ProjectId,
  [Parameter(Mandatory = $true)][string]$PlanPath,
  [string]$ProjectName
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
$root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
if ($ProjectId -notmatch '^[1-9][0-9]{0,14}$') { throw '프로젝트 번호가 올바르지 않습니다.' }
$handoffRoot = Assert-GSCodeDirectory (Join-Path $root 'handoffs')
# 파일 검증과 원본 보존은 실제 저장소로 옮길 때 같은 Copy-GSCodePlan 함수로 다시 확인한다.
$fullPlan = [IO.Path]::GetFullPath($PlanPath)
$workspaceRoot = (Join-Path $root 'workspaces').TrimEnd('\') + '\'
if (-not $fullPlan.StartsWith($workspaceRoot, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($fullPlan) -notmatch '^PLAN(?:\.draft(?:-[0-9]+)?)?\.md$' -or -not (Test-Path -LiteralPath $fullPlan -PathType Leaf)) { throw '이 도우미에서 저장한 기획서를 지정해 주세요.' }
$handoff = @{ planPath = $fullPlan }
if (-not [string]::IsNullOrWhiteSpace($ProjectName)) { $handoff.projectName = $ProjectName }
Write-GSCodeJson (Join-Path $handoffRoot ('project-' + $ProjectId + '.json')) $handoff
Write-Output '기획서를 개발 단계에 전달할 준비를 마쳤어요.'
