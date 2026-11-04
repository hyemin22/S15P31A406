Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Test-GSCodeDesktopApp([ValidateSet('codex', 'claude')][string]$Client) {
  # 앱과 독립 CLI는 별도 제품이다. PATH 명령이나 URL 등록만으로 앱 설치를 판단하지 않는다.
  $names = if ($Client -eq 'codex') { @('OpenAI.Codex') } else { @('Claude', 'Anthropic.Claude') }
  foreach ($name in $names) {
    if (@(Get-AppxPackage -Name $name -ErrorAction Stop).Count -gt 0) { return $true }
  }
  if ($Client -eq 'claude') {
    foreach ($path in @((Join-Path $env:LOCALAPPDATA 'AnthropicClaude/claude.exe'), (Join-Path $env:LOCALAPPDATA 'Programs/Claude/Claude.exe'))) {
      if (Test-Path -LiteralPath $path -PathType Leaf) { return $true }
    }
  }
  return $false
}

function Get-GSCodeChatGptStoreUri {
  return 'ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS'
}

function Get-GSCodeChatGptEngine {
  # 대화에 MCP 도구가 없는 경우의 보완 호출만 앱에 포함된 엔진을 쓴다.
  # 앱 설치 확인·설치·기획 시작은 이 함수에 의존하지 않는다. 독립 CLI나 PATH는 검색하지 않는다.
  $package = Get-AppxPackage -Name OpenAI.Codex -ErrorAction Stop | Select-Object -First 1
  if ($package) {
    $engine = Join-Path $package.InstallLocation 'app/resources/codex.exe'
    if (Test-Path -LiteralPath $engine -PathType Leaf) { return $engine }
  }
  throw 'ChatGPT 앱의 보완 연결 기능을 확인하지 못했어요. 앱에 제공된 GSCode MCP 도구를 사용하거나 앱을 업데이트해 주세요.'
}

Export-ModuleMember -Function Test-GSCodeDesktopApp, Get-GSCodeChatGptStoreUri, Get-GSCodeChatGptEngine
