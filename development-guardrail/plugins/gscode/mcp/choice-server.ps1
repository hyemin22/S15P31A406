# Windows PowerShell 5.1 / MCP stdio. 파일·네트워크 접근 없이 호스트 입력 폼만 요청한다.
$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$pending = $null
$supportsForm = $false
$sequence = 0

function Send-Message($Value) {
  [Console]::WriteLine(($Value | ConvertTo-Json -Depth 30 -Compress))
}
function Send-Result($Id, $Value) {
  Send-Message @{ jsonrpc = '2.0'; id = $Id; result = $Value }
}
function Send-ToolResult($Id, [string]$Status, $Ids = @(), [string]$Message = '') {
  $body = @{ status = $Status; selectedIds = @($Ids); message = $Message }
  Send-Result $Id @{ isError = ($Status -in @('invalid', 'unsupported', 'error', 'busy')); content = @(@{ type = 'text'; text = ($body | ConvertTo-Json -Compress -Depth 8) }); structuredContent = $body }
}
function Assert-Text($Value, [int]$Maximum) {
  if ($Value -isnot [string] -or [string]::IsNullOrWhiteSpace($Value) -or $Value.Length -gt $Maximum) { throw '문자열 길이를 확인해 주세요.' }
}

$inputSchema = @{
  type = 'object'; additionalProperties = $false; required = @('question', 'options')
  properties = @{
    question = @{ type = 'string'; minLength = 1; maxLength = 1000; description = '사용자에게 보여 줄 질문. 비밀값·회사 데이터 원문 제외.' }
    options = @{ type = 'array'; minItems = 2; maxItems = 50; items = @{
      type = 'object'; additionalProperties = $false; required = @('id', 'label')
      properties = @{ id = @{ type = 'string'; minLength = 1; maxLength = 100 }; label = @{ type = 'string'; minLength = 1; maxLength = 150 } }
    } }
  }
}

while ($null -ne ($line = [Console]::ReadLine())) {
  try { $request = $line | ConvertFrom-Json } catch {
    Send-Message @{ jsonrpc = '2.0'; id = $null; error = @{ code = -32700; message = 'Invalid JSON' } }
    continue
  }
  $id = $request.id
  if (-not $request.method) {
    if ($null -eq $pending -or $id -ne $pending.formId) { continue }
    $call = $pending; $pending = $null
    if ($request.error) { Send-ToolResult $call.callId 'error' @() '호스트가 입력 폼을 처리하지 못했습니다.'; continue }
    $answer = $request.result
    if ($answer.action -in @('cancel', 'decline')) { Send-ToolResult $call.callId $answer.action; continue }
    $values = $answer.content.selections
    if ($answer.action -ne 'accept' -or $values -isnot [array] -or $values.Count -lt 1) {
      Send-ToolResult $call.callId 'invalid' @() '복수 선택 응답 형식이 올바르지 않습니다.'; continue
    }
    $selected = @(); $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $valid = $true
    foreach ($value in $values) {
      $match = @($call.options | Where-Object { $_.label -ceq $value })
      if ($value -isnot [string] -or $match.Count -ne 1 -or -not $seen.Add($value)) { $valid = $false; break }
      $selected += $match[0].id
    }
    if ($valid) { Send-ToolResult $call.callId 'accepted' $selected } else { Send-ToolResult $call.callId 'invalid' @() '선택지에 없는 값 또는 중복 값입니다.' }
    continue
  }
  switch ($request.method) {
    'initialize' {
      $capability = $request.params.capabilities.elicitation
      $supportsForm = ($null -ne $capability) -and (($null -ne $capability.form) -or (@($capability.PSObject.Properties).Count -eq 0))
      Send-Result $id @{ protocolVersion = $request.params.protocolVersion; capabilities = @{ tools = @{} }; serverInfo = @{ name = 'gscode-choice'; version = '1.0.0' } }
    }
    'notifications/initialized' { }
    'notifications/cancelled' {
      if ($null -ne $pending -and $request.params.requestId -eq $pending.callId) {
        Send-Message @{ jsonrpc = '2.0'; method = 'notifications/cancelled'; params = @{ requestId = $pending.formId; reason = 'Original tool call cancelled' } }
        $pending = $null
      }
    }
    'ping' { Send-Result $id @{} }
    'tools/list' {
      Send-Result $id @{ tools = @(@{
        name = 'select_multiple'; description = 'GSCode 복수 선택: 채팅 호스트의 입력 폼에서 여러 항목을 선택받습니다. selectedIds는 입력 options의 실제 ID입니다. accepted만 완료이며 cancel/decline은 동의가 아닙니다. 공개·배포·문의 전송을 실행하지 않습니다.'
        inputSchema = $inputSchema
        annotations = @{ readOnlyHint = $true; destructiveHint = $false; openWorldHint = $false; idempotentHint = $false }
      }) }
    }
    'tools/call' {
      if ($request.params.name -ne 'select_multiple') { Send-ToolResult $id 'invalid' @() '알 수 없는 도구입니다.'; continue }
      if ($null -ne $pending) { Send-ToolResult $id 'busy' @() '기존 선택 응답을 먼저 기다려 주세요.'; continue }
      try {
        $argsObject = $request.params.arguments
        Assert-Text $argsObject.question 1000
        if (@($argsObject.PSObject.Properties.Name | Where-Object { $_ -notin @('question', 'options') }).Count) { throw '지원하지 않는 입력입니다.' }
        if ($argsObject.options -isnot [array] -or $argsObject.options.Count -lt 2 -or $argsObject.options.Count -gt 50) { throw '선택지는 2~50개여야 합니다.' }
        $ids = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $labels = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($option in $argsObject.options) {
          Assert-Text $option.id 100; Assert-Text $option.label 150
          if (@($option.PSObject.Properties.Name | Where-Object { $_ -notin @('id', 'label') }).Count -or -not $ids.Add($option.id) -or -not $labels.Add($option.label)) { throw '선택지 ID와 표시 이름은 중복 없이 지정해야 합니다.' }
        }
      } catch { Send-ToolResult $id 'invalid' @() $_.Exception.Message; continue }
      if (-not $supportsForm) { Send-ToolResult $id 'unsupported' @() '현재 호스트가 MCP 입력 폼을 지원하지 않습니다.'; continue }
      $sequence++
      $pending = @{ callId = $id; formId = "choice-$sequence"; options = $argsObject.options }
      Send-Message @{ jsonrpc = '2.0'; id = $pending.formId; method = 'elicitation/create'; params = @{
        mode = 'form'; message = $argsObject.question
        requestedSchema = @{ type = 'object'; required = @('selections'); properties = @{
          selections = @{ type = 'array'; title = '여러 항목 선택'; items = @{ type = 'string'; enum = @($argsObject.options | ForEach-Object { $_.label }) }; minItems = 1; uniqueItems = $true }
        } }
      } }
    }
    default {
      if ($null -ne $id) { Send-Message @{ jsonrpc = '2.0'; id = $id; error = @{ code = -32601; message = 'Method not found' } } }
    }
  }
}
