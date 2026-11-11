param(
  [Parameter(Mandatory = $true)]
  [ValidateSet('list_projects', 'get_project', 'search_similar_projects', 'list_data_sources', 'list_templates', 'get_rules', 'get_rule', 'check_project_name', 'create_project')][string]$Tool,
  [Parameter(Mandatory = $true)][string]$ArgumentsFile,
  [switch]$CreationApproved
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$phase = 'BUNDLE'
try {
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Launcher.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Prerequisites.psm1') -Force
  Import-Module (Join-Path $PSScriptRoot 'GSCode.Connection.psm1') -Force
  $root = Assert-GSCodeDirectory (Split-Path -Parent $PSScriptRoot)
  $config = Assert-GSCodeBundle $root
  $phase = 'INPUT'
  $argumentPath = if ([IO.Path]::IsPathRooted($ArgumentsFile)) { [IO.Path]::GetFullPath($ArgumentsFile) } else { [IO.Path]::GetFullPath((Join-Path (Get-Location).Path $ArgumentsFile)) }
  $workspace = (Assert-GSCodeDirectory (Get-Location).Path).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
  if (-not $argumentPath.StartsWith($workspace, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetExtension($argumentPath) -ne '.json') { throw '도구 입력은 현재 작업 폴더 안의 JSON 파일로 전달해 주세요.' }
  $argumentFile = Get-Item -LiteralPath $argumentPath
  if ($argumentFile.Length -gt 65536 -or ($argumentFile.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '도구 입력 파일을 확인해 주세요.' }
  $null = Assert-GSCodeDirectory $argumentFile.DirectoryName
  $toolArguments = [IO.File]::ReadAllText($argumentPath) | ConvertFrom-Json
  if ($toolArguments -isnot [PSCustomObject]) { throw '도구 입력은 JSON 객체여야 해요.' }
  # 생성 승인을 확인하기 전에는 네트워크 연결이나 새 API 컨텍스트도 만들지 않는다.
  if ($Tool -eq 'create_project' -and -not $CreationApproved) { throw '기획 확인에서 이대로 만들기를 선택한 뒤 생성 요청을 실행해 주세요.' }
  Update-GSCodeToolPath
  Set-GSCodeLocalCa $root
  # 앱에 포함된 엔진만 보완 호출에 사용한다. 독립 CLI를 탐지하거나 설치하지 않는다.
  $phase = 'CONFIG'
  try { $cli = Get-GSCodeChatGptEngine } catch { throw (New-GSCodeConnectionError 'engine-missing') }
  if ((Get-GSCodeMcpServerUrl $cli).TrimEnd('/') -ne $config.mcpUrl.TrimEnd('/')) { throw (New-GSCodeConnectionError 'config') }
  $phase = 'CALL'
  $result = Invoke-GSCodeMcpTool $cli $Tool $toolArguments -CreationApproved:$CreationApproved
  if (-not $result.PSObject.Properties['isError'] -and -not $result.PSObject.Properties['content']) { throw 'Invalid MCP result' }
  [Console]::Out.WriteLine(($result | ConvertTo-Json -Depth 30 -Compress))
} catch {
  # CLI의 원문 stderr나 OAuth 정보 대신 안전한 사용자 안내만 반환한다.
  $messages = @{
    BUNDLE = '설치 파일을 확인하지 못했어요. 시작 도우미를 다시 준비해 주세요.'
    INPUT = '입력 파일과 생성 승인 여부를 확인해 주세요.'
    CONFIG = '설치한 GSCode 서버와 현재 연결 설정을 확인해 주세요.'
    CALL = 'GSCode 호출을 완료하지 못했어요. 연결과 서버 상태를 확인해 주세요.'
  }
  $failure = if ($phase -in @('CONFIG', 'CALL') -and (Get-Command Get-GSCodeConnectionErrorCode -ErrorAction SilentlyContinue)) { Get-GSCodeConnectionErrorCode $_ } else { $null }
  $errorInfo = @{ code = ('ERR-LAUNCHER-MCP-' + $phase); message = $messages[$phase] }
  if ($failure) {
    # 분류된 연결 오류는 분류별 고정 안내만 돌려준다. 인증 오류와 네트워크·인증서·시간 초과를 구분할 수 있게 한다.
    $errorInfo.reason = $failure
    $errorInfo.message = $_.Exception.Message
  }
  [Console]::Out.WriteLine((@{ isError = $true; error = $errorInfo } | ConvertTo-Json -Depth 5 -Compress))
  exit 1
}
