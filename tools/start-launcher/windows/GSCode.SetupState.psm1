Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function ConvertFrom-GSCodeSetupJson([string]$Text) {
  # Windows PowerShell 5.1의 ConvertFrom-Json은 대소문자만 다른 JSON 키를 거절한다.
  # .NET 기본 JSON 읽기는 대소문자를 구분하는 Dictionary로 모든 사용자 키를 보존한다.
  Add-Type -AssemblyName System.Web.Extensions
  $serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
  $serializer.MaxJsonLength = [int]::MaxValue
  $serializer.RecursionLimit = 100
  return ,($serializer.DeserializeObject($Text))
}

function Get-GSCodeSetupDigest([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return 'absent' }
  if (Test-Path -LiteralPath $Path -PathType Leaf) { return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }
  $prefix = [IO.Path]::GetFullPath($Path).TrimEnd('\') + '\'
  $lines = @(Get-ChildItem -LiteralPath $Path -File -Recurse -Force | Sort-Object FullName | ForEach-Object { $_.FullName.Substring($prefix.Length) + ':' + (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash })
  return $lines -join '|'
}

function ConvertTo-GSCodeSetupCanonical($Value) {
  if ($null -eq $Value) { return 'null' }
  if ($Value -is [Collections.IDictionary]) {
    $pairs = @($Value.get_Keys() | Sort-Object -CaseSensitive | ForEach-Object { ($_ | ConvertTo-Json -Compress) + ':' + (ConvertTo-GSCodeSetupCanonical $Value[$_]) })
    return '{' + ($pairs -join ',') + '}'
  }
  if ($Value -is [pscustomobject]) {
    $pairs = @($Value.PSObject.Properties | Sort-Object Name -CaseSensitive | ForEach-Object { ($_.Name | ConvertTo-Json -Compress) + ':' + (ConvertTo-GSCodeSetupCanonical $_.Value) })
    return '{' + ($pairs -join ',') + '}'
  }
  if ($Value -is [array]) { return '[' + ((@($Value | ForEach-Object { ConvertTo-GSCodeSetupCanonical $_ })) -join ',') + ']' }
  return ConvertTo-Json -InputObject $Value -Compress -Depth 100
}

function Get-GSCodeSetupJsonSlot($Object, [string[]]$Keys) {
  $cursor = $Object
  foreach ($key in $Keys) {
    if ($cursor -is [Collections.IDictionary]) {
      if ($cursor.get_Keys() -cnotcontains $key) { return @{ exists = $false; value = $null } }
      $cursor = $cursor[$key]
      continue
    }
    if ($null -eq $cursor -or $cursor -isnot [pscustomobject]) { return @{ exists = $false; value = $null } }
    $property = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
    if (-not $property.Count) { return @{ exists = $false; value = $null } }
    $cursor = $property[0].Value
  }
  return @{ exists = $true; value = $cursor }
}

function Set-GSCodeSetupJsonSlot($Object, [string[]]$Keys, $Slot) {
  $cursor = $Object
  for ($index = 0; $index -lt $Keys.Count - 1; $index++) {
    $key = $Keys[$index]
    if ($cursor -is [Collections.IDictionary]) {
      if ($cursor.get_Keys() -cnotcontains $key) {
        if (-not $Slot.exists) { return }
        if ($cursor.ContainsKey($key)) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
        $cursor[$key] = [Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
      }
      if ($cursor[$key] -isnot [Collections.IDictionary] -and $cursor[$key] -isnot [pscustomobject]) { throw 'GSSETUP: 설정 구조가 변경되어 자동 복원을 중단했습니다. 백업을 확인해 주세요.' }
      $cursor = $cursor[$key]
      continue
    }
    $exact = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
    if (-not $exact.Count) {
      if (-not $Slot.exists) { return }
      if ($cursor.PSObject.Properties[$key]) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
      $cursor | Add-Member -NotePropertyName $key -NotePropertyValue ([pscustomobject]@{})
    }
    if ($cursor.$key -isnot [pscustomobject] -and $cursor.$key -isnot [Collections.IDictionary]) { throw 'GSSETUP: 설정 구조가 변경되어 자동 복원을 중단했습니다. 백업을 확인해 주세요.' }
    $cursor = $cursor.$key
  }
  $key = $Keys[-1]
  if ($cursor -is [Collections.IDictionary]) {
    if ($Slot.exists) {
      if ($cursor.get_Keys() -cnotcontains $key -and $cursor.ContainsKey($key)) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
      $cursor[$key] = $Slot.value
    } elseif ($cursor.get_Keys() -ccontains $key) { $null = $cursor.Remove($key) }
    return
  }
  $exact = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
  if ($Slot.exists) {
    if (-not $exact.Count -and $cursor.PSObject.Properties[$key]) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
    $cursor | Add-Member -NotePropertyName $key -NotePropertyValue $Slot.value -Force
  } elseif ($exact.Count) { $cursor.PSObject.Properties.Remove($key) }
}

function Get-GSCodeSetupTomlItems([string]$Text) {
  # 문자열·주석을 먼저 소비한다. 여러 줄 안내문 안의 [table]은 설정 테이블이 아니다.
  $key = '(?:[A-Za-z0-9_-]+|"(?:\\.|[^"\\\r\n])*"|''[^''\r\n]*'')'
  $keyPath = $key + '(?:[ \t]*\.[ \t]*' + $key + ')*'
  $header = '(?<header>^[ \t]*\[\[?[ \t]*(?<key>' + $keyPath + ')[ \t]*\]\]?[ \t]*(?:#[^\r\n]*)?(?:\r?\n|$))'
  $assignment = '(?<assignment>^[ \t]*(?<assignmentKey>' + $keyPath + ')[ \t]*=)'
  $values = '"""(?s:(?:\\.|(?!""").)*?)""""{0,2}|''''''(?s:.*?)''''''''{0,2}|"(?:\\[^\r\n]|[^"\\\r\n])*"|''[^''\r\n]*''|#[^\r\n]*'
  $brackets = '(?<bracket>[\[\]{}])'
  $tokens = '(?m)' + $values + '|' + $header + '|' + $assignment + '|' + $brackets + '|(?<invalid>["''])'
  $scope = ''
  $depth = 0
  foreach ($token in [regex]::Matches($Text, $tokens)) {
    if ($token.Groups['invalid'].Success) { throw 'GSSETUP: Codex 설정 문자열의 형식을 확인하지 못했습니다. 기존 설정은 유지했습니다.' }
    if ($token.Groups['bracket'].Success) {
      $depth += $(if ($token.Value -in @('[','{')) { 1 } else { -1 })
      if ($depth -lt 0) { throw 'GSSETUP: Codex 설정 괄호의 형식을 확인하지 못했습니다. 기존 설정은 유지했습니다.' }
      continue
    }
    $isHeader = $token.Groups['header'].Success
    if (-not $isHeader -and -not $token.Groups['assignment'].Success) { continue }
    if ($depth -gt 0) {
      # 중첩 배열의 ["value"] 줄도 테이블 제목처럼 보일 수 있다.
      if ($isHeader) {
        foreach ($value in [regex]::Matches($token.Value, ($values + '|' + $brackets))) {
          if ($value.Groups['bracket'].Success) { $depth += $(if ($value.Value -in @('[','{')) { 1 } else { -1 }) }
        }
      }
      continue
    }
    $rawKey = if ($isHeader) { $token.Groups['key'].Value } else { $token.Groups['assignmentKey'].Value }
    $segments = @([regex]::Matches($rawKey, $key) | ForEach-Object {
      $part = $_.Value
      if ($part.StartsWith('"')) {
        try { ConvertFrom-Json $part } catch { throw 'GSSETUP: Codex 설정 키의 형식을 확인하지 못했습니다. 기존 설정은 유지했습니다.' }
      } elseif ($part.StartsWith("'")) { $part.Substring(1, $part.Length - 2) }
      else { $part }
    })
    $name = $segments -join [char]31
    if ($isHeader) {
      $scope = $name
      [pscustomobject]@{ Kind='table'; Index=$token.Index; Name=$name; Array=$token.Value.TrimStart().StartsWith('[[') }
    } else {
      [pscustomobject]@{ Kind='assignment'; Name=($(if ($scope) { $scope + [char]31 } else { '' }) + $name); Scope=$scope }
    }
  }
  if ($depth -ne 0) { throw 'GSSETUP: Codex 설정 괄호의 형식을 확인하지 못했습니다. 기존 설정은 유지했습니다.' }
}

function Get-GSCodeSetupOwnedText([string]$Text, [string]$Kind, [string]$Key, [switch]$Exact) {
  if ($Kind -eq 'dotenv') {
    $pattern = '(?m)^[ \t]*(?:export[ \t]+)?' + [regex]::Escape($Key) + '[ \t]*=[^\r\n]*(?:\r?\n|$)'
    $parts = @([regex]::Matches($Text, $pattern))
  } else {
    $items = @(Get-GSCodeSetupTomlItems $Text)
    $headers = @($items | Where-Object { $_.Kind -eq 'table' })
    $name = (@($Key.Split('.') | ForEach-Object { $_.Trim('"', "'") }) -join [char]31)
    foreach ($item in @($items | Where-Object { $_.Kind -eq 'assignment' })) {
      $insideOwned = $item.Scope -ceq $name -or $item.Scope.StartsWith(($name + [char]31), [StringComparison]::Ordinal)
      if ($item.Name -ceq $name -or $name.StartsWith(($item.Name + [char]31), [StringComparison]::Ordinal) -or (-not $insideOwned -and $item.Name.StartsWith(($name + [char]31), [StringComparison]::Ordinal))) {
        throw 'GSSETUP: GSCode 설정의 인라인·점 표기 형식은 자동 변경할 수 없습니다. 기존 설정을 유지했습니다. 일반 테이블 형식으로 확인해 주세요.'
      }
    }
    $parts = @(for ($index=0; $index -lt $headers.Count; $index++) {
      $item = $headers[$index]
      if ($item.Name -cne $name -and ($Exact -or -not $item.Name.StartsWith(($name + [char]31), [StringComparison]::Ordinal))) { continue }
      if ($item.Array) { throw 'GSSETUP: GSCode 설정은 일반 TOML 테이블이어야 합니다. 기존 설정은 유지했습니다.' }
      $end = if ($index + 1 -lt $headers.Count) { $headers[$index + 1].Index } else { $Text.Length }
      [pscustomobject]@{ Index=$item.Index; Length=($end-$item.Index); Value=$Text.Substring($item.Index, $end-$item.Index) }
    })
  }
  return @{ parts=$parts; value=((@($parts | ForEach-Object { $_.Value })) -join '') }
}

function Remove-GSCodeSetupOwnedText([string]$Text, $Owned) {
  foreach ($part in @($Owned.parts | Sort-Object Index -Descending)) { $Text = $Text.Remove($part.Index, $part.Length) }
  return $Text
}

function Get-GSCodeSetupCodexMcp([string]$Text) {
  $key = 'mcp_servers.gscode-start'
  $blocks = (Get-GSCodeSetupOwnedText $Text 'toml' $key -Exact).parts
  if ((Get-GSCodeSetupOwnedText $Text 'toml' $key).parts.Count -gt $blocks.Count) { throw 'GSSETUP: GSCode 연결에 사용자 지정 하위 설정이 있습니다. 기존 설정을 확인해 주세요.' }
  if ($blocks.Count -gt 1) { throw 'GSSETUP: GSCode 설정이 중복됩니다. AI 설정의 중복 등록을 확인해 주세요.' }
  if (-not $blocks.Count) { return $null }
  $block = $blocks[0]
  $url = $null; $urlStart = 0; $urlLength = 0; $hasEnabled = $false
  $urlPattern = '^[ \t]*(?:url|"url"|''url'')[ \t]*=[ \t]*(?<literal>(?<quote>["''])(?<url>[^"''\r\n]+)\k<quote>)[ \t]*(?:#[^\r\n]*)?$'
  $enabledPattern = '^[ \t]*(?:enabled|"enabled"|''enabled'')[ \t]*=[ \t]*(?<enabled>true|false)[ \t]*(?:#[^\r\n]*)?$'
  foreach ($line in [regex]::Matches($block.Value, '(?m)^[^\r\n]*(?:\r?\n|$)')) {
    $value = $line.Value.TrimEnd("`r", "`n")
    if (-not $value.Trim() -or $value -match '^\s*(#|\[)') { continue }
    $urlMatch = [regex]::Match($value, $urlPattern)
    if ($urlMatch.Success -and $null -eq $url) {
      $url = $urlMatch.Groups['url'].Value
      $urlStart = $line.Index + $urlMatch.Groups['literal'].Index
      $urlLength = $urlMatch.Groups['literal'].Length
      continue
    }
    if ([regex]::IsMatch($value, $enabledPattern) -and -not $hasEnabled) { $hasEnabled = $true; continue }
    throw 'GSSETUP: Codex GSCode 연결에 사용자 지정 옵션이 있습니다. 기존 설정을 확인해 주세요.'
  }
  if ($null -eq $url) { throw 'GSSETUP: Codex GSCode 연결의 URL을 확인하지 못했습니다. 기존 설정을 확인해 주세요.' }
  # enabled와 주석은 사용자 설정이다. 갱신할 URL 문자열의 위치만 돌려준다.
  return [pscustomobject]@{ block=$block; url=$url; urlStart=$urlStart; urlLength=$urlLength }
}

function Set-GSCodeSetupCodexMcpUrl([string]$Text, [string]$Url) {
  $server = Get-GSCodeSetupCodexMcp $Text
  if (-not $server -or $server.url -ceq $Url) { return $Text }
  $updated = $server.block.Value.Remove($server.urlStart, $server.urlLength).Insert($server.urlStart, ($Url | ConvertTo-Json -Compress))
  return $Text.Remove($server.block.Index, $server.block.Length).Insert($server.block.Index, $updated)
}

function Get-GSCodeSetupRollbackContent($Entry, [string]$Before, [string]$After, [string]$Current) {
  if ($Entry.kind -eq 'json') {
    $old = if ($Before) { ConvertFrom-GSCodeSetupJson $Before } else { [pscustomobject]@{} }
    $installed = if ($After) { ConvertFrom-GSCodeSetupJson $After } else { [pscustomobject]@{} }
    $result = if ($Current) { ConvertFrom-GSCodeSetupJson $Current } else { [pscustomobject]@{} }
    foreach ($keys in $Entry.keys) {
      $original = Get-GSCodeSetupJsonSlot $old $keys
      $expected = Get-GSCodeSetupJsonSlot $installed $keys
      $now = Get-GSCodeSetupJsonSlot $result $keys
      $actualValue = ConvertTo-GSCodeSetupCanonical ([pscustomobject]$now)
      if ($actualValue -cne (ConvertTo-GSCodeSetupCanonical ([pscustomobject]$expected)) -and $actualValue -cne (ConvertTo-GSCodeSetupCanonical ([pscustomobject]$original))) { throw 'GSSETUP: GSCode 설정에 외부 변경이 있어 자동 복원을 중단했습니다. 현재 설정과 백업을 확인해 주세요.' }
      Set-GSCodeSetupJsonSlot $result $keys $original
      # 이번 설치가 만든 관리 항목의 부모만 비었을 때 제거한다.
      for ($depth = $keys.Count - 1; $depth -gt 0; $depth--) {
        $parentKeys = @($keys[0..($depth - 1)])
        $parent = Get-GSCodeSetupJsonSlot $result $parentKeys
        $oldParent = Get-GSCodeSetupJsonSlot $old $parentKeys
        $emptyObject = ($parent.value -is [Collections.IDictionary] -and $parent.value.get_Count() -eq 0) -or ($parent.value -is [pscustomobject] -and @($parent.value.PSObject.Properties).Count -eq 0)
        if ($parent.exists -and $emptyObject -and -not $oldParent.exists) { Set-GSCodeSetupJsonSlot $result $parentKeys @{ exists = $false; value = $null } }
      }
    }
    if ((ConvertTo-GSCodeSetupCanonical $result) -ceq (ConvertTo-GSCodeSetupCanonical $old)) { return $Before }
    return ConvertTo-Json -InputObject $result -Depth 100
  }
  $result = $Current
  foreach ($key in $Entry.keys) {
    $old = Get-GSCodeSetupOwnedText $Before $Entry.kind $key
    $installed = Get-GSCodeSetupOwnedText $After $Entry.kind $key
    $now = Get-GSCodeSetupOwnedText $result $Entry.kind $key
    if ($now.value.Trim() -cne $installed.value.Trim() -and $now.value.Trim() -cne $old.value.Trim()) { throw 'GSSETUP: GSCode 설정에 외부 변경이 있어 자동 복원을 중단했습니다. 현재 설정과 백업을 확인해 주세요.' }
    $result = Remove-GSCodeSetupOwnedText $result $now
    if ($old.value) { $result = $result.TrimEnd() + [Environment]::NewLine + $old.value }
  }
  # 동일 내용은 원래 바이트·주석·배치를 사용한다.
  $oldOther = $Before; $newOther = $Current
  foreach ($key in $Entry.keys) {
    $part = Get-GSCodeSetupOwnedText $oldOther $Entry.kind $key; $oldOther = Remove-GSCodeSetupOwnedText $oldOther $part
    $part = Get-GSCodeSetupOwnedText $newOther $Entry.kind $key; $newOther = Remove-GSCodeSetupOwnedText $newOther $part
  }
  if ($oldOther.Trim() -ceq $newOther.Trim()) { return $Before }
  return $result
}

function Set-GSCodeSetupAtomicFile([string]$Path, [byte[]]$Bytes, [switch]$Remove) {
  # 교체 전에 같은 볼륨에 내용을 준비해 실패해도 원래 파일을 남긴다.
  if ($Remove) { if (Test-Path -LiteralPath $Path) { [IO.File]::Delete($Path) }; return }
  $parent = [IO.Path]::GetDirectoryName($Path)
  $null = [IO.Directory]::CreateDirectory($parent)
  $temporary = $Path + '.' + [Guid]::NewGuid().ToString('N') + '.restore'
  try {
    [IO.File]::WriteAllBytes($temporary, $Bytes)
    if ([IO.File]::Exists($Path)) { [IO.File]::Replace($temporary, $Path, ($temporary + '.previous')); [IO.File]::Delete($temporary + '.previous') }
    else { [IO.File]::Move($temporary, $Path) }
  } finally { if ([IO.File]::Exists($temporary)) { [IO.File]::Delete($temporary) } }
}

Export-ModuleMember -Function *-GSCodeSetup*
